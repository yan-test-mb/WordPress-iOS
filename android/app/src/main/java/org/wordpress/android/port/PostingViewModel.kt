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
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import org.json.JSONException

enum class Screen { Connect, Sites, Dashboard, SiteSettings, Me, AccountSettings, AppSettings, Posts, Preview, Edit, Stats, Reconnect, Media }

private val DemoSite = SiteSummary("demo", "Demo site")

const val SEARCH_MIN_LENGTH = 2
private const val SEARCH_DELAY_MS = 400L
private const val SITE_DETAILS_RETRY_MS = 5_000L

data class PostSearch(
    val query: String = "",
    val results: List<Post> = emptyList(),
    val page: Int = 1,
    val hasMore: Boolean = false,
    val loading: Boolean = false,
    val searched: Boolean = false,
    val error: String? = null,
    val minLength: Int = SEARCH_MIN_LENGTH,
) {
    val term: String get() = query.trim()
    val active: Boolean get() = term.length >= minLength
}

data class PostingState(
    val screen: Screen = Screen.Connect,
    val sites: List<SiteSummary> = emptyList(),
    val site: SiteSummary? = null,
    val connectionId: String? = null,
    val canManageSite: Boolean = false,
    val hasAccountSettings: Boolean = false,
    val signedInToWordPressCom: Boolean = false,
    val waitingForWordPressCom: Boolean = false,
    val reconnectWordPressCom: Boolean = false,
    val siteSettings: SiteSettings? = null,
    val siteSettingsDraft: SiteSettingsDraft = SiteSettingsDraft(),
    val account: SiteAccount? = null,
    val accountEmailError: String? = null,
    val posts: List<Post> = emptyList(),
    val current: Post? = null,
    val demoCreationToken: String? = null,
    internal val selfHostedPostDraftToken: String? = null,
    internal val queuedDraftEditorId: Long? = null,
    val page: Int = 1,
    val hasMore: Boolean = false,
    val busy: Boolean = false,
    val refreshing: Boolean = false,
    val search: PostSearch? = null,
    val error: String? = null,
    val conflict: PostConflict? = null,
    val postConflicts: Map<Long, PostConflict> = emptyMap(),
    val publishedPost: Post? = null,
    val customPostTypes: List<CustomPostType> = emptyList(),
    val customPostType: CustomPostType? = null,
    val customPostFilter: CustomPostFilter = CustomPostFilter.All,
    val customAuthorId: Long? = null,
    val canCreateCustomPost: Boolean = false,
    val customPostSaveNotice: Int? = null,
) {
    val isDemo: Boolean get() = site?.id == DemoSite.id
    internal val canCreateInCurrentList: Boolean
        get() = if (customPostType == null) site?.canCreatePost == true else canCreateCustomPost
}

internal data class SelfHostedPostDraftLocation(
    val siteId: String,
    val username: String,
    val userId: Long?,
    val token: String?,
    val typeSlug: String?,
    val filter: CustomPostFilter,
    val queuedEditorId: Long? = null,
) {
    fun belongsTo(session: SiteSession?): Boolean {
        val posts = session?.posts as? WordPressPosts ?: return false
        val signedInUsername = posts.selfHostedUsername ?: return false
        if (session.summary.id != siteId) return false
        return if (userId != null && posts.userId != null) userId == posts.userId
        else username.equals(signedInUsername, ignoreCase = true)
    }
}

class PostingViewModel internal constructor(
    application: Application,
    private val wordPressCom: WordPressComOAuth,
    private val discoverSelfHosted: (String) -> String = { WordPressPosts.discoverSite(it) },
    private val restoreSite: (SelfHostedCredentials) -> WordPressPosts = { WordPressPosts.restore(it) },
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
    private val appPreferences = application.getSharedPreferences("app_settings", 0)
    private val customPostCreations = application.getSharedPreferences("custom-post-creations", 0)
    private val customPostAuthors = application.getSharedPreferences("custom-post-authors", 0)
    private val wordPressComSession = WordPressComSessionStore(application)
    private val sessions = SiteSessions()
    private val activeSession get() = sessions[state.site?.id]
    internal val customAuthorUserId: Long?
        get() = state.customPostType?.takeIf { it.supports("author") }
            ?.let { (activeSession?.posts as? WordPressPosts)?.userId }
    internal val postOrganization: PostOrganization?
        get() = if (state.customPostType != null) null else when (val posts = activeSession?.posts) {
            is WordPressPosts -> posts.organization
            is DemoPosts -> posts.organization
            else -> null
        }
    private var searchJob: Job? = null
    private var hasLoadedWordPressComSites = false
    private var meParent = Screen.Connect
    private var sitesParent = Screen.Dashboard
    private val selfHostedSession = SelfHostedSessionStore(application)
    private val offline = OfflinePostSync(
        LocalPostEdits(application.getSharedPreferences("offline-post-edits", 0)),
        recordedCreation = { customPostCreations.getLong(it, 0L).takeIf { id -> id > 0 } },
        recordCreation = { token, id -> customPostCreations.edit().putLong(token, id).commit() },
    )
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
    private var retryWhenIdle = false
    private var savedSelfHostedId: String? = null
    private var selfHostedDetailsToRefresh: String? by mutableStateOf(null)
    internal val hasStaleSiteDetails: Boolean
        get() = state.connectionId?.let { it == selfHostedDetailsToRefresh } == true
    private var restoredConnections = false
    internal var restoringMediaSearch by mutableStateOf(false)
        private set
    private var activeWork: Job? = null
    private var customTypeDiscovery: Job? = null
    private var pendingSelfHostedPostDraft: SelfHostedPostDraftLocation? = null
    internal val mediaLibrary = MediaLibraryViewModel(viewModelScope)
    private var pendingMediaDetail: MediaDetailLocation? = null
    private var loadPostsOnMediaExit = false
    internal var statsSource: StatsSource? = null
        private set

    val wordPressComConfigured: Boolean get() = wordPressCom.isConfigured
    private val hasWordPressComToken get() = wordPressComConfigured && wordPressComSession.hasToken()

    var state by mutableStateOf(PostingState(
        screen = if (hasWordPressComToken) Screen.Sites else Screen.Connect,
        signedInToWordPressCom = hasWordPressComToken,
        waitingForWordPressCom = wordPressComConfigured && wordPressComSession.pendingState() != null,
    ))
        private set

    init {
        connectivity.registerDefaultNetworkCallback(networkCallback)
    }

    var appearance by mutableStateOf(AppAppearance.fromPreference(appPreferences.getString("appearance", null)))
        private set

    internal val readerReblogSites: List<SiteSummary>
        get() = state.sites.filter { it.wordpressComId != null && it.canCreatePost }

    internal val readerReblogSitesLoaded: Boolean get() = hasLoadedWordPressComSites

    internal fun prepareReaderReblogSites() {
        if (!hasLoadedWordPressComSites) refreshWordPressComSites()
    }

    internal fun prepareReaderReblogDraft(post: ReaderPost, siteId: String): ReaderReblogDraft? {
        if (state.busy || !state.signedInToWordPressCom || post.isPrivate) return null
        if (readerReblogSites.none { it.id == siteId }) return null
        state = state.copy(error = null)
        return ReaderReblogDraft.from(post, siteId)
    }

    internal fun closeReaderReblog() {
        state = state.copy(error = null)
    }

    internal fun readerReblogMediaRepository(siteId: String): MediaRepository? =
        (sessions[siteId]?.posts as? WordPressPosts)?.mediaRepository()

    internal var savedReaderReblogId by mutableStateOf<String?>(null)
        private set

    internal fun saveReaderReblog(draft: ReaderReblogDraft, title: String, body: String, options: PostSaveOptions) {
        if (state.busy || savedReaderReblogId == draft.id) return
        val posts = sessions[draft.siteId]?.posts
        if (!state.signedInToWordPressCom || readerReblogSites.none { it.id == draft.siteId } || posts == null) {
            state = state.copy(error = "The selected site is unavailable. Your changes haven’t been saved.")
            return
        }
        work(load = { offline.save(posts, null, title, body, options) }) { savedReaderReblogId = draft.id }
    }

    internal fun restoreSavedConnections(
        settingsSite: String? = null,
        settingsDraft: SiteSettingsDraft = SiteSettingsDraft(),
        selfHostedPostDraft: SelfHostedPostDraftLocation? = null,
        mediaDetail: MediaDetailLocation? = null,
        mediaSearch: Pair<String, String>? = null,
        gateSite: String? = null,
        statsGate: Boolean = false,
    ) {
        if (restoredConnections) return
        restoredConnections = true
        val startupWork = activeWork
        val selectSelfHosted = startupWork == null && !state.isDemo
        restoringMediaSearch = selectSelfHosted && mediaSearch != null && selfHostedSession.hasCredentials()
        pendingSelfHostedPostDraft = selfHostedPostDraft.takeIf { selectSelfHosted }
        pendingMediaDetail = mediaDetail
        viewModelScope.launch {
            try {
                startupWork?.join()
                if (selfHostedSession.hasCredentials()) {
                    restoreSelfHosted(selectSelfHosted, settingsSite, settingsDraft, mediaSearch, gateSite, statsGate)
                    activeWork?.join()
                    if (state.screen == Screen.SiteSettings) loadSiteSettings()
                }
            } finally {
                restoringMediaSearch = false
            }
            restoreWordPressCom()
        }
    }

    internal fun selfHostedPostDraftLocation(): SelfHostedPostDraftLocation? {
        val siteId = state.site?.id
        val type = state.customPostType?.slug
        val token = state.selfHostedPostDraftToken
        val posts = activeSession?.posts as? WordPressPosts
        val username = posts?.selfHostedUsername
        val editorId = state.queuedDraftEditorId
        if (state.screen == Screen.Edit && (state.current == null && token != null || editorId != null) &&
            siteId != null && username != null
        ) {
            return SelfHostedPostDraftLocation(
                siteId, username, posts.userId, token, type, state.customPostFilter, editorId,
            )
        }
        return pendingSelfHostedPostDraft?.takeIf {
            siteId == null || canResumeSelfHostedPostDraft(it)
        }
    }

    private fun canResumeSelfHostedPostDraft(draft: SelfHostedPostDraftLocation): Boolean =
        draft.belongsTo(activeSession) &&
            (state.screen == Screen.Dashboard ||
            state.screen == Screen.Posts && state.customPostType?.slug == draft.typeSlug &&
            state.customPostFilter == draft.filter)

    private suspend fun restoreSelfHostedPostDraft(types: List<CustomPostType>?, pulled: Boolean = false) {
        val draft = pendingSelfHostedPostDraft ?: return
        activeWork?.join()
        if (pendingSelfHostedPostDraft != draft || !canResumeSelfHostedPostDraft(draft) || state.busy) return
        val allowOfflineDraftRecovery = draft.typeSlug == null && draft.queuedEditorId == null
        if (state.screen == Screen.Posts || draft.typeSlug == null) {
            navigate(Screen.Posts)
            loadPosts(pulled = pulled, allowOfflineDraftRecovery = allowOfflineDraftRecovery)
        } else {
            val type = types?.firstOrNull { it.slug == draft.typeSlug }
            if (type == null) {
                if (types != null) pendingSelfHostedPostDraft = null
                return
            }
            navigate(Screen.Posts)
            changePostList(type, draft.filter)
        }
        activeWork?.join()
        if (!canResumeSelfHostedPostDraft(draft) || state.busy || state.error != null) return
        val token = draft.token
        val existingId = draft.queuedEditorId.takeIf { token == null }
        val serverId = existingId ?: token?.let { customPostCreations.getLong(it, 0L) } ?: 0L
        val posts = currentPosts() ?: return
        val queuedPost = when {
            existingId != null -> offline.queuedPost(posts, existingId)
            serverId == 0L && token != null -> offline.queuedCreation(posts, token)
            else -> null
        }
        if (serverId != 0L || queuedPost != null) {
            work(
                load = { queuedPost ?: posts.open(serverId) },
                reconnectOnRejection = true,
                update = { post ->
                    pendingSelfHostedPostDraft = null
                    if (post.isEditable && post.status == "draft") {
                        val editorId = draft.queuedEditorId ?: queuedPost?.id
                        state = state.copy(
                            screen = Screen.Edit,
                            current = post,
                            selfHostedPostDraftToken = draft.token.takeIf { editorId != null },
                            queuedDraftEditorId = editorId,
                        )
                    } else {
                        showPost(post, post.id)
                    }
                },
            )
            return
        }
        create(token ?: return)
        if (state.screen == Screen.Edit && state.selfHostedPostDraftToken == token) {
            pendingSelfHostedPostDraft = null
        }
    }

    private fun restoreWordPressCom() {
        if (!state.busy && state.screen == Screen.Sites && !hasLoadedWordPressComSites) refreshWordPressComSites()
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
        if (hasStaleSiteDetails) {
            discoverCustomPostTypes(refreshSiteDetails = true)
        }
        if (pendingSelfHostedPostDraft?.let(::canResumeSelfHostedPostDraft) == true) {
            if (customTypeDiscovery?.isActive != true) discoverCustomPostTypes()
            return
        }
        if ((activeSession?.posts as? WordPressPosts)?.needsSelfHostedUserId == true &&
            state.screen in setOf(Screen.Posts, Screen.Preview)
        ) {
            loadPosts()
            return
        }
        when (state.screen) {
            Screen.Posts -> if (state.posts.any(Post::hasOfflineChanges)) loadPosts()
            Screen.Preview -> state.current?.takeIf(Post::hasOfflineChanges)?.let { open(it.id, openResolver = false) }
            Screen.Dashboard -> {
                val posts = activeSession?.posts ?: return
                if (posts.offlineEditsKey != null) work(load = {
                    if (offline.hasPending(posts)) offline.list(posts, 1)
                }) {}
            }
            else -> Unit
        }
    }
    fun startWordPressCom(): HttpUrl? {
        if (!wordPressComConfigured || state.busy || state.screen != Screen.Connect || state.signedInToWordPressCom) return null
        val requestState = WordPressComOAuth.newState()
        wordPressComSession.startSignIn(requestState)
        state = state.copy(waitingForWordPressCom = true, error = null)
        return wordPressCom.authorizationUrl(requestState)
    }

    fun cancelWordPressCom(error: String? = null) {
        wordPressComSession.clearPending()
        state = state.copy(waitingForWordPressCom = false, error = error)
    }

    fun finishWordPressCom(uri: String) {
        if (!wordPressComConfigured || state.busy || state.screen != Screen.Connect) return
        val pending = wordPressComSession.pendingState() ?: return
        val callback = wordPressCom.callback(uri, pending) ?: return
        when (callback) {
            WordPressComOAuth.Callback.Denied -> cancelWordPressCom("WordPress.com sign-in was declined.")
            WordPressComOAuth.Callback.Invalid -> cancelWordPressCom("WordPress.com returned an invalid sign-in response.")
            is WordPressComOAuth.Callback.Code -> {
                cancelWordPressCom()
                navigate(Screen.Sites)
                loadWordPressComSites {
                    wordPressCom.exchange(callback.value).also(wordPressComSession::saveToken)
                }
            }
        }
    }

    fun refreshWordPressComSites() {
        if (!state.signedInToWordPressCom) return
        val previous = sessions.summaries.filter { it.wordpressComId != null }.associate { it.id to sessions[it.id]?.posts }
        loadWordPressComSites(previous, ::readWordPressComToken)
    }

    private fun loadWordPressComSites(previous: Map<String, Posts?> = emptyMap(), token: () -> String) = work(
        reconnectOnRejection = true,
        wordPressComRequest = true,
        load = {
            val accessToken = token()
            wordPressCom.sites(accessToken).map { site ->
                val userId = (previous[site.id] as? WordPressPosts)?.userIdForWordPressComToken(accessToken)
                SiteSession(site, wordPressCom.posts(site, accessToken, userId))
            }
        },
        update = { sites ->
            hasLoadedWordPressComSites = true
            sessions.replaceWordPressCom(sites)
            val selected = sessions[state.site?.id]
            state = state.copy(
                sites = sessions.summaries,
                site = selected?.summary,
                connectionId = selected?.connectionId,
                canManageSite = selected?.canManageSite == true,
                hasAccountSettings = selected?.preferences != null,
                signedInToWordPressCom = true,
            )
        },
        onFailure = {
            if (!hasWordPressComToken) removeWordPressComSites()
            else state = state.copy(signedInToWordPressCom = true)
        },
    )

    internal fun readWordPressComToken(): String = wordPressComSession.readToken()
        ?: throw WordPressComAuthException(401)

    fun signOutWordPressCom() = work(
        load = wordPressComSession::clearToken,
        update = { removeWordPressComSites() },
    )

    private fun removeWordPressComSites() {
        hasLoadedWordPressComSites = false
        sessions.replaceWordPressCom(emptyList())
        state = state.copy(signedInToWordPressCom = false, sites = sessions.summaries)
        if (state.site?.wordpressComId != null || state.site == null) showDashboard(null)
    }

    internal suspend fun discoverSite(site: String): String = withContext(Dispatchers.IO) { discoverSelfHosted(site) }

    fun connect(site: String, username: String, password: String) = work(
        load = {
            val posts = connectToSite(site, username, password)
            val session = selfHostedSite(posts)
            selfHostedSession.save(posts.credentials(password))
            session
        },
        update = {
            pendingSelfHostedPostDraft = pendingSelfHostedPostDraft?.takeIf { draft -> draft.belongsTo(it) }
            pendingMediaDetail = pendingMediaDetail?.takeIf { draft ->
                (it.posts as? WordPressPosts)?.let(draft::belongsTo) == true
            }
            savedSelfHostedId = it.summary.id
            addSite(it)
            restorePendingMediaDetail()
        },
    )

    internal fun connect(loadRepository: () -> Pair<Posts, String>) = work(
        load = loadRepository,
        update = { (posts, label) -> addSite(SiteSession(SiteSummary(label, label), posts)) },
    )

    private fun selfHostedSite(posts: WordPressPosts): SiteSession {
        val metadata = posts.siteMetadata()
        return SiteSession(
            SiteSummary(posts.siteAddress, metadata.title, posts.siteAddress, timeZone = metadata.timeZone),
            posts,
            preferences = posts,
            canManageSite = metadata.canManageSite,
        )
    }

    private fun restoreSelfHosted(
        select: Boolean,
        settingsSite: String?,
        settingsDraft: SiteSettingsDraft,
        mediaSearch: Pair<String, String>?,
        gateSite: String?,
        statsGate: Boolean,
    ) = work(
        reconnectOnRejection = select,
        load = {
            selfHostedSession.read()?.let { credentials ->
                val restored = restoreSite(credentials)
                var posts = restored
                val firstPage = if (select) runCatching {
                    posts = credentials.verifyAccount(restored, selfHostedSession::save)
                    offline.list(posts, 1)
                } else null
                selfHostedSite(posts) to firstPage
            }
        },
        update = { restored ->
            if (restored != null) {
                val (restoredSession, firstPage) = restored
                val canCreate = firstPage?.getOrNull()?.page?.canCreatePost
                val session = if (canCreate == null) restoredSession else {
                    restoredSession.copy(summary = restoredSession.summary.copy(canCreatePost = canCreate))
                }
                savedSelfHostedId = session.summary.id
                if (select) {
                    val restoreError = firstPage?.exceptionOrNull()
                    if (firstPage?.getOrNull()?.fromOfflineCache == true ||
                        restoreError is IOException && restoreError !is WordPressRequestException
                    ) {
                        selfHostedDetailsToRefresh = session.connectionId
                    }
                    addSite(session)
                    val rejected = (restoreError as? WordPressRequestException)?.credentialsRejected == true
                    if (!rejected && (restoreError == null || restoreError is IOException) && restorePendingMediaDetail()) {
                        return@work
                    }
                    if (session.summary.id == settingsSite && session.canManageSite) {
                        state = state.copy(screen = Screen.SiteSettings, siteSettingsDraft = settingsDraft)
                    }
                    if (mediaSearch != null && session.summary.id == mediaSearch.first) {
                        val result = firstPage?.getOrNull()
                        val media = currentMediaRepository()
                        if (media != null && (result != null || restoreError is IOException && restoreError !is WordPressRequestException)) {
                            val site = session.summary.copy(
                                canCreatePost = result?.page?.canCreatePost ?: (result != null && session.summary.canCreatePost),
                            )
                            sessions.put(session.copy(summary = site))
                            state = state.copy(
                                site = site,
                                sites = sessions.summaries,
                                posts = result?.page?.posts.orEmpty(),
                                hasMore = result?.page?.hasMore == true,
                                postConflicts = result?.conflicts.orEmpty().associateBy { it.local.id },
                            )
                            showMedia(media, query = mediaSearch.second, loadPostsOnExit = result == null)
                            return@work
                        }
                    }
                    val page = firstPage?.getOrThrow()
                    if (session.summary.id == gateSite && page != null) {
                        val summary = page.page.canCreatePost?.let { session.summary.copy(canCreatePost = it) }
                            ?: session.summary
                        sessions.put(session.copy(summary = summary))
                        state = state.copy(
                            screen = Screen.Posts,
                            site = summary,
                            sites = sessions.summaries,
                            posts = page.page.posts,
                            hasMore = page.page.hasMore,
                            postConflicts = page.conflicts.associateBy { it.local.id },
                        )
                        if (statsGate) showStats(null)
                    }
                } else {
                    sessions.put(session)
                    state = state.copy(sites = sessions.summaries)
                }
            }
        },
    )

    fun clearConnectError() {
        if (state.screen == Screen.Connect && !state.busy && state.error != null) {
            state = state.copy(error = null)
        }
    }

    fun openDemo() {
        if (!state.busy) addSite(SiteSession(DemoSite, demo, connectionId = DemoSite.id))
    }

    fun restoreDemo(screen: Screen, postId: Long?, creationToken: String?, searchQuery: String?) {
        if (activeSession != null || state.busy || screen == Screen.Connect) return
        val session = SiteSession(DemoSite, demo, connectionId = DemoSite.id)
        if (screen !in setOf(Screen.Posts, Screen.Preview, Screen.Edit, Screen.Stats, Screen.Media)) {
            addSite(session)
            return
        }
        work(
            load = { demo.list(1) to creationToken?.let(demo::createdPostId) },
            update = { (page, committedId) ->
                addSite(session)
                state = state.copy(screen = Screen.Posts, posts = page.posts, hasMore = page.hasMore)
                if (screen == Screen.Stats) {
                    showStats(DemoStats)
                    return@work
                }
                if (screen == Screen.Media) {
                    showMedia(demoMedia)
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
                if (searchQuery != null) {
                    state = state.copy(search = PostSearch())
                    updateSearch(searchQuery)
                }
            },
        )
    }

    private fun addSite(session: SiteSession) {
        sessions.put(session)
        showDashboard(session)
    }

    private fun showDashboard(session: SiteSession?) {
        searchJob?.cancel()
        statsSource = null
        state = PostingState(
            screen = when {
                session != null -> Screen.Dashboard
                sessions.summaries.isNotEmpty() || state.signedInToWordPressCom -> Screen.Sites
                else -> Screen.Connect
            },
            sites = sessions.summaries,
            site = session?.summary,
            connectionId = session?.connectionId,
            canManageSite = session?.canManageSite == true,
            hasAccountSettings = session?.preferences != null,
            signedInToWordPressCom = state.signedInToWordPressCom,
        )
        discoverCustomPostTypes()
    }

    private fun discoverCustomPostTypes(refreshSiteDetails: Boolean = false) {
        customTypeDiscovery?.cancel()
        val connectionId = state.connectionId ?: return
        val posts = activeSession?.posts as? WordPressPosts ?: return
        customTypeDiscovery = viewModelScope.launch {
            val (types, typesComplete, metadata) = withContext(Dispatchers.IO) {
                val (types, typesComplete) = try {
                    posts.customPostTypes() to true
                } catch (error: WordPressRequestException) {
                    null to (error.status == 401 || error.status == 403)
                } catch (_: IOException) {
                    null to false
                } catch (_: JSONException) {
                    null to false
                }
                Triple(types, typesComplete, if (refreshSiteDetails) posts.siteMetadata() else null)
            }
            if (state.connectionId == connectionId) {
                if (metadata?.fromResponse == true) {
                    activeSession?.let { session ->
                        val site = session.summary.copy(label = metadata.title, timeZone = metadata.timeZone)
                        sessions.put(session.copy(summary = site, canManageSite = metadata.canManageSite))
                        state = state.copy(site = site, sites = sessions.summaries, canManageSite = metadata.canManageSite)
                    }
                    if (typesComplete) selfHostedDetailsToRefresh = null
                }
                if (types != null) state = state.copy(customPostTypes = types)
                restoreSelfHostedPostDraft(types)
            }
        }
    }

    internal suspend fun retryStaleSiteDetails() {
        while (hasStaleSiteDetails) {
            delay(SITE_DETAILS_RETRY_MS)
            if (hasStaleSiteDetails && !state.busy && state.conflict == null && customTypeDiscovery?.isActive != true) {
                discoverCustomPostTypes(refreshSiteDetails = true)
                customTypeDiscovery?.join()
            }
        }
    }

    fun selectSite(id: String) {
        if (!state.busy) sessions[id]?.let {
            showDashboard(it)
            restorePendingMediaDetail()
        }
    }

    fun showSites() {
        if (state.busy || state.screen == Screen.Sites) return
        sitesParent = state.screen
        navigate(Screen.Sites)
        restoreWordPressCom()
    }

    fun showConnect() = navigate(Screen.Connect)

    fun showMe() {
        if (state.busy) return
        meParent = state.screen
        navigate(Screen.Me)
    }

    fun showAppSettings() = navigate(Screen.AppSettings)

    fun changeAppearance(value: AppAppearance) {
        appearance = value
        appPreferences.edit().putString("appearance", value.name).apply()
    }

    fun disconnect() {
        if (state.busy) return
        if (state.site?.wordpressComId != null) return
        val id = state.site?.id ?: return
        if (pendingSelfHostedPostDraft?.siteId == id) pendingSelfHostedPostDraft = null
        if (pendingMediaDetail?.siteId == id) pendingMediaDetail = null
        if (id == savedSelfHostedId) {
            work(load = selfHostedSession::clear) {
                savedSelfHostedId = null
                showDashboard(sessions.remove(id))
            }
        } else {
            showDashboard(sessions.remove(id))
        }
    }

    fun showSiteSettings() {
        if (state.busy || !state.canManageSite) return
        navigate(Screen.SiteSettings)
        loadSiteSettings()
    }

    fun loadSiteSettings() {
        val session = activeSession ?: return
        val preferences = session.preferences ?: return
        work(preferences::settings) { updateSiteSettings(session, it) }
    }

    fun editSiteSettings(draft: SiteSettingsDraft) {
        state = state.copy(siteSettingsDraft = draft)
    }

    fun saveSiteSettings(updated: SiteSettings) {
        val session = activeSession ?: return
        val preferences = session.preferences ?: return
        val previous = state.siteSettings ?: return
        work({ preferences.saveSettings(previous, updated) }) {
            updateSiteSettings(session, it)
            state = state.copy(screen = Screen.Dashboard, siteSettings = null, siteSettingsDraft = SiteSettingsDraft())
        }
    }

    private fun updateSiteSettings(session: SiteSession, settings: SiteSettings) {
        val site = session.summary.copy(label = settings.title.ifBlank { checkNotNull(session.summary.address) })
        sessions.put(session.copy(summary = site))
        state = state.copy(site = site, sites = sessions.summaries, siteSettings = settings)
    }

    fun showAccountSettings() {
        if (state.busy || activeSession?.preferences == null) return
        state = state.copy(screen = Screen.AccountSettings, account = null, accountEmailError = null, error = null)
        loadAccount()
    }

    fun loadAccount() {
        val preferences = activeSession?.preferences ?: return
        work(preferences::account) { state = state.copy(account = it) }
    }

    fun saveAccount(updated: SiteAccount) {
        if (state.busy) return
        val preferences = activeSession?.preferences ?: return
        val previous = state.account ?: return
        clearAccountEmailError()
        work({ preferences.saveAccount(previous, updated) }) {
            state = state.copy(screen = Screen.Me, account = it)
        }
    }

    fun clearAccountEmailError() {
        if (state.accountEmailError != null) state = state.copy(accountEmailError = null)
    }

    fun showPosts() {
        if (state.busy || activeSession == null) return
        navigate(Screen.Posts)
        loadPosts()
    }

    internal fun openCustomPostType(type: CustomPostType) {
        if (state.busy || state.screen != Screen.Dashboard || type !in state.customPostTypes) return
        navigate(Screen.Posts)
        changePostList(type, CustomPostFilter.All)
    }

    internal fun filterCustomPosts(filter: CustomPostFilter) {
        val type = state.customPostType ?: return
        if (state.busy || state.screen != Screen.Posts || state.customPostFilter == filter) return
        changePostList(type, filter)
    }

    private fun changePostList(type: CustomPostType, filter: CustomPostFilter) {
        state = state.copy(
            customPostType = type, customPostFilter = filter,
            customAuthorId = savedCustomAuthor(type, activeSession?.posts), posts = emptyList(), page = 1,
            canCreateCustomPost = activeSession?.customTypesWithCreatePermission?.contains(type.slug) == true,
            hasMore = false, conflict = null, postConflicts = emptyMap(),
            customPostSaveNotice = null,
        )
        loadPosts()
    }

    private fun savedCustomAuthor(type: CustomPostType?, posts: Posts?): Long? {
        if (type == null || !type.supports("author") || posts !is WordPressPosts) return null
        val key = posts.offlineEditsKey ?: return null
        return posts.userId.takeIf { customPostAuthors.getBoolean(key, false) }
    }

    internal fun filterCustomPostAuthor(mine: Boolean) {
        val type = state.customPostType ?: return
        val userId = customAuthorUserId ?: return
        val key = activeSession?.posts?.offlineEditsKey ?: return
        if (state.busy || state.screen != Screen.Posts || (state.customAuthorId == userId) == mine) return
        customPostAuthors.edit().putBoolean(key, mine).apply()
        changePostList(type, state.customPostFilter)
    }

    private fun Posts.forCurrentType(type: CustomPostType?, filter: CustomPostFilter, authorId: Long? = null): Posts =
        if (type != null && this is WordPressPosts) forType(type, filter, authorId) else this

    private fun currentPosts(): Posts? = activeSession?.posts?.forCurrentType(state.customPostType, state.customPostFilter)

    internal fun currentMediaRepository(): MediaRepository? = when (val posts = activeSession?.posts) {
        is WordPressPosts -> posts.mediaRepository()
        is DemoPosts -> demoMedia
        else -> null
    }

    fun openMedia() {
        if (state.screen != Screen.Posts || state.busy) return
        val media = currentMediaRepository() ?: return
        showMedia(media)
    }

    internal fun selfHostedMediaSearch(): Pair<String, String>? {
        val posts = activeSession?.posts as? WordPressPosts ?: return null
        val site = state.site ?: return null
        if (posts.selfHostedUsername == null || state.screen != Screen.Media) return null
        return site.id to mediaLibrary.state.query
    }

    internal fun mediaDetailLocation(): MediaDetailLocation? {
        return activeMediaDetailLocation() ?: pendingMediaDetail
    }

    private fun activeMediaDetailLocation(): MediaDetailLocation? {
        if (state.screen != Screen.Media) return null
        val site = state.site ?: return null
        val posts = activeSession?.posts as? WordPressPosts ?: return null
        val username = posts.selfHostedUsername ?: return null
        val media = mediaLibrary.state
        val item = media.selected ?: return null
        val draft = media.detailDraft?.takeIf { it != item.metadata } ?: return null
        return MediaDetailLocation(
            site.id, username, posts.userId,
            MediaDetailDraft(item, draft, media.query, media.filter),
        )
    }

    private fun restorePendingMediaDetail(): Boolean {
        val pending = pendingMediaDetail ?: return false
        val posts = activeSession?.posts as? WordPressPosts ?: return false
        if (!pending.belongsTo(posts)) return false
        pendingMediaDetail = null
        showMedia(posts.mediaRepository(), pending.draft, loadPostsOnExit = true)
        return true
    }

    private fun showMedia(
        media: MediaRepository,
        detail: MediaDetailDraft? = null,
        query: String = "",
        loadPostsOnExit: Boolean = false,
    ) {
        loadPostsOnMediaExit = loadPostsOnExit
        state = state.copy(screen = Screen.Media, error = null)
        mediaLibrary.open(media, detail, query)
    }

    fun reconnect() {
        if (state.screen == Screen.Reconnect && !state.busy) showConnect()
    }

    internal fun openStats() {
        if (state.busy || state.screen != Screen.Posts) return
        val siteId = state.site?.wordpressComId
        if (siteId == null) {
            showStats(if (state.isDemo) DemoStats else null)
        } else {
            work(
                reconnectOnRejection = true,
                load = { wordPressCom.stats(siteId, readWordPressComToken()) },
                update = ::showStats,
            )
        }
    }

    private fun showStats(source: StatsSource?) {
        statsSource = source
        state = state.copy(screen = Screen.Stats, error = null)
    }

    private fun navigate(screen: Screen) {
        if (!state.busy) state = state.copy(screen = screen, error = null)
    }

    internal fun reconnectFromStats() {
        if (state.screen != Screen.Stats || state.site?.wordpressComId == null || state.busy) return
        state = state.copy(busy = true)
        viewModelScope.launch {
            try {
                showReconnect(wordPressComRejected = true)
            } finally {
                state = state.copy(busy = false)
            }
        }
    }

    fun refresh() {
        if (state.busy || state.screen != Screen.Posts) return
        val search = state.search
        if (search?.active == true) {
            runSearch(search.term, page = 1, delayMs = 0, pulled = true)
        } else if (pendingSelfHostedPostDraft?.let(::canResumeSelfHostedPostDraft) == true) {
            viewModelScope.launch { restoreSelfHostedPostDraft(types = null, pulled = true) }
        } else {
            loadPosts(pulled = true)
        }
    }

    private data class LoadedPosts(
        val repository: Posts,
        val page: Int,
        val result: OfflinePostPage,
        val zone: ZoneId?,
        val authorId: Long?,
    )

    fun loadPosts(more: Boolean = false, pulled: Boolean = false, allowOfflineDraftRecovery: Boolean = false) {
        val session = activeSession ?: return
        if (state.busy) return
        val posts = session.posts
        val page = if (more) state.page + 1 else 1
        state = state.copy(refreshing = pulled)
        val type = state.customPostType
        val filter = state.customPostFilter
        val cached = PostPage(state.posts, state.hasMore, canCreatePost = state.canCreateCustomPost.takeIf { type != null })
        work(
            reconnectOnRejection = true,
            load = {
                val verified = when {
                    posts !is WordPressPosts -> posts
                    session.summary.wordpressComId != null && posts.userId == null -> {
                        val token = readWordPressComToken()
                        wordPressCom.posts(session.summary, token, wordPressCom.userId(token))
                    }
                    posts.needsSelfHostedUserId && session.summary.id == savedSelfHostedId ->
                        selfHostedSession.read()?.verifyAccount(posts, selfHostedSession::save) ?: posts
                    else -> posts
                }
                val author = savedCustomAuthor(type, verified)
                val collection = verified.forCurrentType(type, filter, author)
                val listed = offline.list(collection, page, cached, allowEmptyOfflineFallback = allowOfflineDraftRecovery)
                val canCreatePost = listed.page.canCreatePost
                val (loadedPage, loaded) = if (type == null && more && canCreatePost != null &&
                    canCreatePost != session.summary.canCreatePost
                ) {
                    1 to offline.list(collection, 1)
                } else page to listed
                val zone = if (loadedPage == 1 && verified is WordPressPosts &&
                    session.summary.wordpressComId == null && loaded.page.posts.any(Post::isScheduled)
                ) verified.siteMetadata().timeZone else null
                LoadedPosts(verified, loadedPage, loaded, zone, author)
            },
            update = { (verified, loadedPage, loaded, zone, author) ->
                val (result, conflicts) = loaded
                val site = session.summary.copy(
                    canCreatePost = result.canCreatePost.takeIf { type == null } ?: session.summary.canCreatePost,
                    timeZone = zone ?: session.summary.timeZone,
                )
                val createPermissions = when {
                    type == null || result.canCreatePost == null -> session.customTypesWithCreatePermission
                    result.canCreatePost -> session.customTypesWithCreatePermission + type.slug
                    else -> session.customTypesWithCreatePermission - type.slug
                }
                sessions.put(session.copy(
                    summary = site, posts = verified, preferences = verified as? SitePreferences ?: session.preferences,
                    customTypesWithCreatePermission = createPermissions,
                ))
                val filtered = result.posts.filter { filter.matches(it) && it.matchesCustomAuthor(author) }
                val listed = if (loadedPage > 1) (state.posts + filtered).distinctBy(Post::id) else filtered
                state = state.copy(
                    site = site,
                    sites = sessions.summaries,
                    page = loadedPage,
                    posts = listed,
                    hasMore = result.hasMore,
                    customAuthorId = author,
                    canCreateCustomPost = type != null && result.canCreatePost == true,
                    postConflicts = state.postConflicts.filterKeys { id ->
                        listed.any { it.id == id && it.hasOfflineChanges }
                    } + conflicts.associateBy { it.local.id },
                )
            },
        )
    }

    fun startSearch() {
        if (state.screen == Screen.Posts && activeSession != null && state.search == null) {
            state = state.copy(search = PostSearch(minLength = if (state.customPostType == null) SEARCH_MIN_LENGTH else 1))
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
        state = state.copy(search = PostSearch(query = query, minLength = search.minLength), refreshing = false)
        if (term.length >= search.minLength) {
            runSearch(term, page = 1, delayMs = if (state.customPostType == null) SEARCH_DELAY_MS else 100L)
        }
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

    private fun runSearch(
        term: String,
        page: Int,
        delayMs: Long,
        pulled: Boolean = false,
        reloadLoadedPages: Boolean = false,
    ) {
        val session = activeSession ?: return
        val type = state.customPostType
        val collection = session.posts.forCurrentType(type, CustomPostFilter.All)
        fun current() = state.search?.takeIf {
            it.term == term && state.connectionId == session.connectionId && state.customPostType == type
        }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(delayMs)
            current()?.let { state = state.copy(search = it.copy(loading = true, error = null), refreshing = pulled) }
            val cachedResults = current()?.results.orEmpty()
            try {
                val (loadedPage, result) = withContext(Dispatchers.IO) {
                    var currentPage = if (reloadLoadedPages) 1 else page
                    var results = offline.search(collection, currentPage, term, cachedResults)
                    while (currentPage < page && results.hasMore) {
                        val next = offline.search(collection, ++currentPage, term)
                        results = next.copy(posts = (results.posts + next.posts).distinctBy(Post::id))
                    }
                    currentPage to results
                }
                val search = current() ?: return@launch
                state = state.copy(search = search.copy(
                    results = if (page > 1 && !reloadLoadedPages) {
                        (search.results + result.posts).distinctBy(Post::id)
                    } else result.posts,
                    page = loadedPage,
                    hasMore = result.hasMore,
                    loading = false,
                    searched = true,
                ))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val credentialsRejected = (error as? WordPressRequestException)?.credentialsRejected == true ||
                    (error as? WordPressComAuthException)?.credentialsRejected == true
                if (credentialsRejected && state.screen == Screen.Posts && current() != null) {
                    state = state.copy(search = null)
                    showReconnect(session.summary.wordpressComId != null)
                    return@launch
                }
                current()?.let { state = state.copy(search = it.copy(loading = false, error = errorMessage(error))) }
            } finally {
                if (current() != null) state = state.copy(refreshing = false)
            }
        }
    }

    fun open(id: Long) = open(id, openResolver = true)

    private fun open(id: Long, openResolver: Boolean) {
        val posts = currentPosts() ?: return
        work(
            load = { offline.open(posts, id) },
            update = { (post, conflict, validationError) ->
                if (conflict != null && openResolver) {
                    state = state.copy(posts = updatedPosts(post, id))
                } else {
                    showPost(post, id)
                }
                updateConflict(id, post, conflict, openResolver)
                if (validationError != null) state = state.copy(screen = Screen.Edit, error = validationError)
            },
        )
    }

    fun create() = create(null)

    private fun create(restoredToken: String?) {
        if (!state.busy && state.screen == Screen.Posts && state.canCreateInCurrentList) {
            state = state.copy(
                screen = Screen.Edit,
                current = null,
                demoCreationToken = if (state.isDemo) UUID.randomUUID().toString() else null,
                selfHostedPostDraftToken = if ((activeSession?.posts as? WordPressPosts)?.selfHostedUsername != null) {
                    restoredToken ?: UUID.randomUUID().toString()
                } else null,
                queuedDraftEditorId = null,
                error = null,
                customPostSaveNotice = null,
            )
        }
    }

    fun edit() {
        val post = state.current ?: return
        if (!state.busy && post.isEditable) {
            val isQueuedDraft = post.hasOfflineChanges && post.status == "draft"
            val token = if (isQueuedDraft) {
                currentPosts()?.let { offline.queuedCreationToken(it, post.id) }
            } else null
            val editorId = post.id.takeIf {
                token != null || (isQueuedDraft && it > 0 && (activeSession?.posts as? WordPressPosts)?.selfHostedUsername != null)
            }
            state = state.copy(
                screen = Screen.Edit, error = null, customPostSaveNotice = null,
                selfHostedPostDraftToken = token, queuedDraftEditorId = editorId,
            )
        }
    }

    fun save(title: String, body: String, publish: Boolean = false) {
        val previous = state.current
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
        if (previous == null && !state.canCreateInCurrentList) return
        val creationToken = state.demoCreationToken
        val selfHostedCreationToken = state.selfHostedPostDraftToken.takeIf { previous == null }
        work(
            load = {
                if (creationToken == null) {
                    offline.save(posts, previous, title, body, options, selfHostedCreationToken).also { result ->
                        if (selfHostedCreationToken != null && result.post.id > 0L) {
                            customPostCreations.edit().putLong(selfHostedCreationToken, result.post.id).commit()
                        }
                    }
                } else {
                    PostSyncResult(demo.create(creationToken, title, body, options))
                }
            },
            update = { (saved, conflict, validationError) ->
                if (validationError != null) {
                    state = state.copy(current = saved, posts = updatedPosts(saved, previous?.id ?: saved.id), error = validationError)
                    return@work
                }
                val previousId = previous?.id ?: saved.id
                val isUpdatingPublished = previous?.status == "publish" && saved.status == "publish"
                val keepEditorOpen = conflict == null && !saved.hasOfflineChanges && (
                    isUpdatingPublished || (state.customPostType != null && saved.status == "draft")
                )
                val notice = if (conflict == null && !saved.hasOfflineChanges) {
                    when {
                        isUpdatingPublished -> R.string.post_updated_notice
                        state.customPostType != null && saved.status == "draft" -> R.string.custom_posts_draft_saved
                        state.customPostType != null && saved.status == "publish" -> R.string.custom_posts_published
                        else -> null
                    }
                } else null
                val newlyPublished = state.customPostType == null && saved.status == "publish" && !isUpdatingPublished &&
                    !saved.hasOfflineChanges && conflict == null
                when {
                    keepEditorOpen -> state = state.copy(
                        screen = Screen.Edit,
                        current = saved,
                        posts = updatedPosts(saved, previousId),
                        demoCreationToken = null,
                        customPostSaveNotice = notice,
                    )
                    notice != null || newlyPublished -> state = state.copy(
                        screen = Screen.Posts,
                        current = null,
                        posts = updatedPosts(saved, previousId),
                        demoCreationToken = null,
                        customPostSaveNotice = notice,
                        publishedPost = saved.takeIf { newlyPublished },
                    )
                    else -> showPost(saved, previousId)
                }
                updateConflict(previousId, saved, conflict, openResolver = false)
                state.search?.takeIf(PostSearch::active)?.let { runSearch(it.term, page = 1, delayMs = 0) }
            },
        )
    }

    private fun showPost(post: Post, previousId: Long) {
        state = state.copy(
            screen = Screen.Preview, current = post, posts = updatedPosts(post, previousId),
            demoCreationToken = null, selfHostedPostDraftToken = null, queuedDraftEditorId = null,
            customPostSaveNotice = null, publishedPost = null,
        )
    }

    fun dismissPublishSuccess() {
        state = state.copy(publishedPost = null)
    }

    private fun updatedPosts(post: Post, previousId: Long): List<Post> {
        if (!state.customPostFilter.matches(post) || !post.matchesCustomAuthor(state.customAuthorId)) {
            return state.posts.filterNot { it.id == previousId }
        }
        return if (state.posts.any { it.id == previousId }) {
            state.posts.map { if (it.id == previousId) post else it }.distinctBy(Post::id)
        } else {
            listOf(post) + state.posts
        }
    }

    private fun updateConflict(id: Long, post: Post, conflict: PostConflict?, openResolver: Boolean) {
        val conflicts = when {
            conflict != null -> state.postConflicts + (id to conflict)
            !post.hasOfflineChanges -> state.postConflicts - id
            else -> state.postConflicts
        }
        state = state.copy(conflict = conflict.takeIf { openResolver }, postConflicts = conflicts)
    }

    fun retryPost(id: Long) {
        val posts = currentPosts() ?: return
        work(
            load = { offline.open(posts, id) },
            update = { (post, conflict, validationError) ->
                state = state.copy(posts = updatedPosts(post, id), error = validationError)
                updateConflict(id, post, conflict, openResolver = true)
            },
        )
    }

    fun cancelConflict() {
        if (!state.busy) state = state.copy(screen = Screen.Posts, current = null, conflict = null, error = null)
    }

    fun resolveConflict(keepLocal: Boolean) {
        val posts = currentPosts() ?: return
        val conflict = state.conflict ?: return
        work(
            load = { offline.resolve(posts, conflict, keepLocal) },
            update = { result ->
                if (result.conflict == null) {
                    val search = state.search
                    state = state.copy(
                        screen = Screen.Posts,
                        current = null,
                        posts = updatedPosts(result.post, conflict.local.id),
                        search = search?.copy(results = search.results.map { post ->
                            if (post.id == conflict.local.id) result.post else post
                        }),
                    )
                    search?.takeIf(PostSearch::active)?.let {
                        runSearch(it.term, page = it.page, delayMs = 0, reloadLoadedPages = true)
                    }
                }
                updateConflict(conflict.local.id, result.post, result.conflict, openResolver = true)
            },
        )
    }

    fun back() {
        if (state.busy) return
        if (state.screen == Screen.Posts && state.search != null) {
            cancelSearch()
            return
        }
        state = when (state.screen) {
            Screen.Edit -> {
                val returnToList = state.current == null || state.customPostSaveNotice == R.string.custom_posts_draft_saved
                state.copy(
                    screen = if (returnToList) Screen.Posts else Screen.Preview,
                    current = state.current.takeUnless { returnToList },
                    customPostSaveNotice = null,
                    demoCreationToken = null,
                    selfHostedPostDraftToken = null,
                    queuedDraftEditorId = null,
                    error = null,
                )
            }
            Screen.Preview -> state.copy(screen = Screen.Posts, current = null, error = null)
            Screen.Media -> {
                if (mediaLibrary.back()) state else {
                    mediaLibrary.close()
                    if (loadPostsOnMediaExit) {
                        loadPostsOnMediaExit = false
                        showPosts()
                        return
                    }
                    state.copy(screen = Screen.Posts)
                }
            }
            Screen.Connect -> if (state.waitingForWordPressCom) {
                cancelWordPressCom()
                state
            } else state.copy(screen = if (state.sites.isEmpty() && !state.signedInToWordPressCom) Screen.Connect else Screen.Sites, error = null)
            Screen.Sites -> if (state.site != null) state.copy(screen = sitesParent, error = null) else state
            Screen.Dashboard -> state
            Screen.Me -> state.copy(screen = meParent, error = null)
            Screen.Stats -> {
                statsSource = null
                state.copy(screen = Screen.Posts)
            }
            Screen.AccountSettings, Screen.AppSettings -> state.copy(screen = Screen.Me, error = null)
            Screen.Posts, Screen.SiteSettings -> state.copy(
                screen = Screen.Dashboard,
                posts = emptyList(),
                page = 1,
                hasMore = false,
                siteSettings = null,
                siteSettingsDraft = SiteSettingsDraft(),
                error = null,
                customPostType = null,
                customPostFilter = CustomPostFilter.All,
                customAuthorId = null,
                canCreateCustomPost = false,
                customPostSaveNotice = null,
            )
            Screen.Reconnect -> if (state.sites.isNotEmpty()) PostingState(
                screen = Screen.Sites,
                sites = state.sites,
                signedInToWordPressCom = state.signedInToWordPressCom,
            ) else state
        }
    }

    private suspend fun showReconnect(wordPressComRejected: Boolean) {
        val clearSavedSite = !wordPressComRejected && savedSelfHostedId != null && state.site?.id == savedSelfHostedId
        try {
            withContext(Dispatchers.IO) {
                if (wordPressComRejected) wordPressComSession.clearToken()
                else if (clearSavedSite) selfHostedSession.clear()
            }
        } catch (error: IOException) {
            state = state.copy(error = error.message)
            return
        }
        if (wordPressComRejected) {
            hasLoadedWordPressComSites = false
            sessions.replaceWordPressCom(emptyList())
        } else {
            if (clearSavedSite) savedSelfHostedId = null
            state.site?.id?.let(sessions::remove)
        }
        statsSource = null
        state = PostingState(
            screen = Screen.Reconnect,
            sites = sessions.summaries,
            signedInToWordPressCom = state.signedInToWordPressCom && !wordPressComRejected,
            reconnectWordPressCom = wordPressComRejected,
        )
    }

    private fun <T> work(
        load: () -> T,
        onFailure: () -> Unit = {},
        reconnectOnRejection: Boolean = false,
        wordPressComRequest: Boolean = state.site?.wordpressComId != null,
        update: (T) -> Unit,
    ) {
        if (state.busy) return
        state = state.copy(busy = true, error = null)
        activeWork = viewModelScope.launch {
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
                    showReconnect(wordPressComRequest)
                } else if (error is AccountEmailException) {
                    state = state.copy(accountEmailError = error.message)
                } else {
                    onFailure()
                    state = state.copy(error = errorMessage(error))
                }
            } finally {
                state = state.copy(busy = false, refreshing = false)
                if (retryWhenIdle) {
                    retryWhenIdle = false
                    retryOfflineChanges()
                }
            }
        }
    }

    private fun errorMessage(error: Exception): String? = when (error) {
        is IllegalArgumentException, is WordPressRequestException,
        is WordPressComAuthException, is SiteSignInException -> error.message
        is JSONException -> "The site returned an unexpected WordPress response."
        is IOException -> "Couldn't connect to the site. Check the address and connection."
        else -> "Something went wrong. Try again."
    }
}
