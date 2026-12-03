package org.wordpress.android.port

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import org.json.JSONException

enum class Screen { Connect, WordPressComSites, Posts, Preview, Edit, Stats, Reconnect, Media }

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
    val error: String? = null,
    val conflict: PostConflict? = null,
    val postConflicts: Map<Long, PostConflict> = emptyMap(),
    val customPostTypes: List<CustomPostType> = emptyList(),
    val customPostType: CustomPostType? = null,
    val customPostFilter: CustomPostFilter = CustomPostFilter.All,
)

class PostingViewModel internal constructor(
    application: Application,
    private val wordPressCom: WordPressComOAuth,
    private val connectToSite: (String, String, String) -> WordPressPosts = { site, username, password ->
        WordPressPosts.connect(site, username, password)
    },
) : AndroidViewModel(application) {
    constructor(application: Application) : this(
        application,
        WordPressComOAuth(BuildConfig.WPCOM_CLIENT_ID, BuildConfig.WPCOM_CLIENT_SECRET, BuildConfig.WPCOM_REDIRECT_URI),
    )

    private val demo = DemoPosts(application.getSharedPreferences("demo", 0))
    private val demoMedia = DemoMedia()
    private val session = WordPressComSessionStore(application)
    private val selfHostedSession = SelfHostedSessionStore(application)
    private val offline = OfflinePostSync(LocalPostEdits(application.getSharedPreferences("offline-post-edits", 0)))
    private val connectivity = checkNotNull(application.getSystemService(ConnectivityManager::class.java))
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        private var validatedNetwork: Network? = null

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                if (validatedNetwork != network) {
                    validatedNetwork = network
                    viewModelScope.launch { retryOfflineChanges() }
                }
            } else {
                onLost(network)
            }
        }

        override fun onLost(network: Network) {
            if (validatedNetwork == network) validatedNetwork = null
        }
    }
    private var repository: Posts? = null
    private var customTypeDiscovery: Job? = null
    private var retryWhenIdle = false
    internal val mediaLibrary = MediaLibraryViewModel(viewModelScope)
    private var selectedWordPressComSiteId: Long? = null
    internal var statsSource: StatsSource? = null
        private set

    val wordPressComConfigured: Boolean get() = wordPressCom.isConfigured

    var state by mutableStateOf(PostingState(
        waitingForWordPressCom = wordPressComConfigured && session.pendingState() != null,
    ))
        private set

    init {
        connectivity.registerDefaultNetworkCallback(networkCallback)
        if (selfHostedSession.hasCredentials()) {
            restoreSelfHosted()
        } else if (wordPressComConfigured && session.hasToken()) {
            state = PostingState(screen = Screen.WordPressComSites, isWordPressCom = true)
            refreshWordPressComSites()
        }
    }

    override fun onCleared() {
        connectivity.unregisterNetworkCallback(networkCallback)
        super.onCleared()
    }

    private fun retryOfflineChanges() {
        if (state.busy) {
            retryWhenIdle = true
            return
        }
        if (state.conflict != null) return
        if ((repository as? WordPressPosts)?.needsSelfHostedUserId == true &&
            state.screen in setOf(Screen.Posts, Screen.Preview)
        ) {
            loadPosts()
            return
        }
        when (state.screen) {
            Screen.Posts -> if (state.posts.any(Post::hasOfflineChanges)) loadPosts()
            Screen.Preview -> state.current?.takeIf(Post::hasOfflineChanges)?.let { open(it.id) }
            else -> Unit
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
        reconnectOnRejection = true,
        load = { wordPressCom.sites(token()) },
        update = { state = state.copy(wordPressComSites = it) },
        onFailure = ::resetIfSignedOut,
    )

    fun openWordPressComSite(site: WordPressComSite) = work(
        reconnectOnRejection = true,
        load = {
            val token = readWordPressComToken()
            val posts = wordPressCom.posts(site, token, wordPressCom.userId(token))
            posts to offline.list(posts, 1)
        },
        update = { (posts, firstPage) ->
            enter(posts, site.name, firstPage, demo = false, wordpressComSite = site)
        },
        onFailure = ::resetIfSignedOut,
    )

    internal fun readWordPressComToken(): String = session.readToken()
        ?: throw WordPressComAuthException(401)

    private fun resetIfSignedOut() {
        if (!session.hasToken()) state = PostingState()
    }

    fun connect(site: String, username: String, password: String) = work(
        load = {
            val posts = connectToSite(site, username, password)
            val firstPage = offline.list(posts, 1)
            selfHostedSession.save(SelfHostedCredentials(posts.siteRoot, username, password, posts.userId))
            posts to firstPage
        },
        update = { (posts, firstPage) -> enter(posts, posts.siteLabel, firstPage, demo = false) },
    )

    internal fun connect(loadRepository: () -> Pair<Posts, String>) = work(
        load = {
            val (posts, label) = loadRepository()
            Triple(posts, label, offline.list(posts, 1))
        },
        update = { (posts, label, firstPage) -> enter(posts, label, firstPage, false) },
    )

    private fun restoreSelfHosted() = work(
        reconnectOnRejection = true,
        load = {
            selfHostedSession.read()?.let { credentials ->
                var posts = WordPressPosts.restore(credentials)
                val firstPage = runCatching {
                    posts = credentials.verifyAccount(posts, selfHostedSession::save)
                    offline.list(posts, 1)
                }
                posts to firstPage
            }
        },
        update = { restored ->
            if (restored != null) {
                val (posts, firstPage) = restored
                enter(posts, posts.siteLabel, firstPage.getOrDefault(OfflinePostPage(PostPage(emptyList()))), demo = false)
                firstPage.getOrThrow()
            }
        },
    )

    fun clearConnectError() {
        if (state.screen == Screen.Connect && !state.busy && state.error != null) {
            state = state.copy(error = null)
        }
    }

    fun openDemo() = work(
        load = { demo.list(1) },
        update = { enter(demo, "Demo site", OfflinePostPage(it), true) },
    )

    fun restoreDemo(screen: Screen, postId: Long?, creationToken: String?) {
        if (repository != null || screen == Screen.Connect) return
        work(
            load = { demo.list(1) to creationToken?.let(demo::createdPostId) },
            update = { (page, committedId) ->
                enter(demo, "Demo site", OfflinePostPage(page), true)
                if (screen == Screen.Stats) {
                    showStats(DemoStats)
                    return@work
                }
                if (screen == Screen.Media) {
                    openMedia()
                    return@work
                }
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
        firstPage: OfflinePostPage,
        demo: Boolean,
        wordpressComSite: WordPressComSite? = null,
    ) {
        repository = posts
        selectedWordPressComSiteId = wordpressComSite?.id
        state = PostingState(
            screen = Screen.Posts,
            siteLabel = label,
            isDemo = demo,
            isWordPressCom = wordpressComSite != null,
            canCreatePost = wordpressComSite?.canEditPosts != false,
            wordPressComSites = if (wordpressComSite != null) state.wordPressComSites else emptyList(),
            posts = firstPage.page.posts,
            hasMore = firstPage.page.hasMore,
            conflict = firstPage.conflicts.firstOrNull(),
            postConflicts = firstPage.conflicts.associateBy { it.local.id },
        )
        discoverCustomPostTypes()
    }

    private fun discoverCustomPostTypes() {
        customTypeDiscovery?.cancel()
        val site = repository as? WordPressPosts ?: return
        customTypeDiscovery = viewModelScope.launch {
            val types = withContext(Dispatchers.IO) {
                try {
                    site.customPostTypes()
                } catch (_: IOException) {
                    null
                } catch (_: JSONException) {
                    null
                }
            }
            if (repository === site && types != null) state = state.copy(customPostTypes = types)
        }
    }

    internal fun openCustomPostType(type: CustomPostType) {
        if (state.busy || state.screen != Screen.Posts || type !in state.customPostTypes) return
        changePostList(type, CustomPostFilter.All)
    }

    internal fun filterCustomPosts(filter: CustomPostFilter) {
        val type = state.customPostType ?: return
        if (state.busy || state.screen != Screen.Posts || state.customPostFilter == filter) return
        changePostList(type, filter)
    }

    private fun changePostList(type: CustomPostType?, filter: CustomPostFilter) {
        state = state.copy(
            customPostType = type, customPostFilter = filter, posts = emptyList(), page = 1,
            hasMore = false, conflict = null, postConflicts = emptyMap(),
        )
        loadPosts()
    }

    private fun Posts.forCurrentType(type: CustomPostType?, filter: CustomPostFilter): Posts =
        if (type != null && this is WordPressPosts) forType(type, filter) else this

    private fun currentPosts(): Posts? = repository?.forCurrentType(state.customPostType, state.customPostFilter)

    fun disconnect() {
        if (state.busy) return
        when {
            state.isWordPressCom -> work(load = session::clearToken, update = { leaveSession() })
            state.isDemo -> leaveSession()
            else -> work(load = selfHostedSession::clear, update = { leaveSession() })
        }
    }

    private fun leaveSession() {
        customTypeDiscovery?.cancel()
        repository = null
        mediaLibrary.close()
        selectedWordPressComSiteId = null
        statsSource = null
        state = PostingState()
    }

    fun openMedia() {
        if (state.screen != Screen.Posts || state.busy) return
        val media = when (val posts = repository) {
            is WordPressPosts -> posts.mediaRepository()
            is DemoPosts -> demoMedia
            else -> return
        }
        state = state.copy(screen = Screen.Media, error = null)
        mediaLibrary.open(media)
    }

    fun reconnect() {
        if (state.screen == Screen.Reconnect && !state.busy) leaveSession()
    }

    internal fun openStats() {
        if (state.busy || state.screen != Screen.Posts) return
        val siteId = selectedWordPressComSiteId
        if (siteId != null) {
            work(
                reconnectOnRejection = true,
                load = { wordPressCom.stats(siteId, readWordPressComToken()) },
                update = ::showStats,
            )
        } else {
            showStats(if (state.isDemo) DemoStats else null)
        }
    }

    private fun showStats(source: StatsSource?) {
        statsSource = source
        state = state.copy(screen = Screen.Stats, error = null)
    }

    internal fun reconnectFromStats() {
        if (state.screen != Screen.Stats || !state.isWordPressCom || state.busy) return
        state = state.copy(busy = true)
        viewModelScope.launch {
            try {
                showReconnect()
            } finally {
                state = state.copy(busy = false)
            }
        }
    }

    fun loadPosts(more: Boolean = false) {
        if (state.busy) return
        val posts = repository ?: return
        val page = if (more) state.page + 1 else 1
        val cached = PostPage(state.posts, state.hasMore)
        val type = state.customPostType
        val filter = state.customPostFilter
        work(
            reconnectOnRejection = true,
            load = {
                val verified = if (posts is WordPressPosts && posts.needsSelfHostedUserId) {
                    selfHostedSession.read()?.verifyAccount(posts, selfHostedSession::save) ?: posts
                } else {
                    posts
                }
                verified to offline.list(verified.forCurrentType(type, filter), page, cached)
            },
            update = { (verified, firstPage) ->
                repository = verified
                if (!more && type == null) discoverCustomPostTypes()
                val (result, conflicts) = firstPage
                val filtered = result.posts.filter(filter::matches)
                val listed = if (more) (state.posts + filtered).distinctBy(Post::id) else filtered
                state = state.copy(
                    page = page,
                    posts = listed,
                    hasMore = result.hasMore,
                    conflict = conflicts.firstOrNull(),
                    postConflicts = state.postConflicts.filterKeys { id ->
                        listed.any { it.id == id && it.hasOfflineChanges }
                    } + conflicts.associateBy { it.local.id },
                )
            },
        )
    }

    fun open(id: Long) {
        val posts = currentPosts() ?: return
        work(
            load = { offline.open(posts, id) },
            update = { (post, conflict) ->
                showPost(post, id)
                updateConflict(id, post, conflict)
            },
        )
    }

    fun create() {
        if (!state.busy && state.screen == Screen.Posts && (state.canCreatePost || state.customPostType != null)) {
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
        val previous = state.current
        if (previous == null && !state.canCreatePost && state.customPostType == null) return
        val status = when {
            publish -> "publish"
            previous == null -> "draft"
            else -> null
        }
        save(title, body, PostSaveOptions(status = status))
    }

    fun save(title: String, body: String, options: PostSaveOptions) {
        val posts = currentPosts() ?: return
        if (state.busy) return
        val previous = state.current
        if (previous == null && !state.canCreatePost && state.customPostType == null) return
        val creationToken = state.demoCreationToken
        work(
            load = {
                if (creationToken == null) {
                    offline.save(posts, previous, title, body, options)
                } else {
                    PostSyncResult(demo.create(creationToken, title, body, options))
                }
            },
            update = { (saved, conflict) ->
                showPost(saved, previous?.id ?: saved.id)
                updateConflict(previous?.id ?: saved.id, saved, conflict)
            },
        )
    }

    private fun showPost(post: Post, previousId: Long) {
        state = state.copy(screen = Screen.Preview, current = post, posts = updatedPosts(post, previousId), demoCreationToken = null)
    }

    private fun updatedPosts(post: Post, previousId: Long): List<Post> {
        if (!state.customPostFilter.matches(post)) return state.posts.filterNot { it.id == previousId }
        return if (state.posts.any { it.id == previousId }) {
            state.posts.map { if (it.id == previousId) post else it }.distinctBy(Post::id)
        } else {
            listOf(post) + state.posts
        }
    }

    private fun updateConflict(id: Long, post: Post, conflict: PostConflict?) {
        val conflicts = when {
            conflict != null -> state.postConflicts + (id to conflict)
            !post.hasOfflineChanges -> state.postConflicts - id
            else -> state.postConflicts
        }
        state = state.copy(conflict = conflict, postConflicts = conflicts)
    }

    fun retryPost(id: Long) {
        val posts = currentPosts() ?: return
        work(
            load = { offline.open(posts, id) },
            update = { (post, conflict) ->
                state = state.copy(posts = updatedPosts(post, id))
                updateConflict(id, post, conflict)
            },
        )
    }

    fun cancelConflict() {
        if (!state.busy) state = state.copy(conflict = null, error = null)
    }

    fun resolveConflict(keepLocal: Boolean) {
        val posts = currentPosts() ?: return
        val conflict = state.conflict ?: return
        work(
            load = { offline.resolve(posts, conflict, keepLocal) },
            update = { result ->
                if (result.conflict == null) showPost(result.post, conflict.local.id)
                updateConflict(conflict.local.id, result.post, result.conflict)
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
            Screen.Media -> {
                if (mediaLibrary.back()) state else {
                    mediaLibrary.close()
                    state.copy(screen = Screen.Posts)
                }
            }
            Screen.Stats -> {
                statsSource = null
                state.copy(screen = Screen.Posts)
            }
            Screen.Posts -> {
                if (state.customPostType != null) changePostList(null, CustomPostFilter.All) else leavePosts()
                state
            }
            Screen.Connect, Screen.WordPressComSites, Screen.Reconnect -> state
        }
    }

    fun leavePosts() {
        if (state.busy) return
        if (state.isDemo) {
            leaveSession()
            return
        }
        if (!state.isWordPressCom) return
        customTypeDiscovery?.cancel()
        repository = null
        selectedWordPressComSiteId = null
        state = PostingState(
            screen = Screen.WordPressComSites,
            isWordPressCom = true,
            wordPressComSites = state.wordPressComSites,
        )
    }

    private suspend fun showReconnect() {
        try {
            withContext(Dispatchers.IO) {
                if (state.isWordPressCom) session.clearToken() else selfHostedSession.clear()
            }
        } catch (error: IOException) {
            state = state.copy(error = error.message)
            return
        }
        customTypeDiscovery?.cancel()
        repository = null
        selectedWordPressComSiteId = null
        statsSource = null
        state = PostingState(
            screen = Screen.Reconnect,
            siteLabel = state.siteLabel,
            isWordPressCom = state.isWordPressCom,
        )
    }

    private fun <T> work(
        reconnectOnRejection: Boolean = false,
        load: () -> T,
        update: (T) -> Unit,
        onFailure: () -> Unit = {},
    ) {
        if (state.busy) return
        state = state.copy(busy = true, error = null)
        viewModelScope.launch {
            try {
                update(withContext(Dispatchers.IO) { load() })
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val credentialsRejected = when (error) {
                    is WordPressRequestException -> error.credentialsRejected
                    is WordPressComAuthException -> error.credentialsRejected
                    else -> false
                }
                if (reconnectOnRejection && credentialsRejected) {
                    showReconnect()
                } else {
                    onFailure()
                    state = state.copy(error = when (error) {
                        is IllegalArgumentException, is WordPressRequestException,
                        is WordPressComAuthException, is SiteSignInException -> error.message
                        is JSONException -> "The site returned an unexpected WordPress response."
                        is IOException -> "Couldn't connect to the site. Check the address and connection."
                        else -> "Something went wrong. Try again."
                    })
                }
            } finally {
                state = state.copy(busy = false)
                if (retryWhenIdle) {
                    retryWhenIdle = false
                    retryOfflineChanges()
                }
            }
        }
    }
}
