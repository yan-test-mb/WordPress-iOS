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

enum class Screen { Connect, Sites, Dashboard, SiteSettings, Me, AccountSettings, AppSettings, Posts, Preview, Edit }

private val DemoSite = SiteSummary("demo", "Demo site")

data class PostingState(
    val screen: Screen = Screen.Connect,
    val sites: List<SiteSummary> = emptyList(),
    val site: SiteSummary? = null,
    val connectionId: String? = null,
    val canManageSite: Boolean = false,
    val hasAccountSettings: Boolean = false,
    val siteSettings: SiteSettings? = null,
    val account: SiteAccount? = null,
    val posts: List<Post> = emptyList(),
    val current: Post? = null,
    val demoCreationToken: String? = null,
    val page: Int = 1,
    val hasMore: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
) {
    val isDemo: Boolean get() = site?.id == DemoSite.id
}

class PostingViewModel(application: Application) : AndroidViewModel(application) {
    private val demo = DemoPosts(application.getSharedPreferences("demo", 0))
    private val appPreferences = application.getSharedPreferences("app_settings", 0)
    private val sessions = SiteSessions()
    private val activeSession get() = sessions[state.site?.id]

    var state by mutableStateOf(PostingState())
        private set

    var appearance by mutableStateOf(AppAppearance.fromPreference(appPreferences.getString("appearance", null)))
        private set

    fun connect(site: String, username: String, password: String) = work(
        load = {
            val posts = WordPressPosts.connect(site, username, password)
            val metadata = posts.siteMetadata()
            SiteSession(
                SiteSummary(posts.siteAddress, metadata.title, posts.siteAddress),
                posts,
                preferences = posts,
                canManageSite = metadata.canManageSite,
            )
        },
        update = ::addSite,
    )

    fun openDemo() {
        if (!state.busy) addSite(SiteSession(DemoSite, demo, connectionId = DemoSite.id))
    }

    fun restoreDemo(screen: Screen, postId: Long?, creationToken: String?) {
        if (activeSession != null || state.busy || screen == Screen.Connect) return
        val session = SiteSession(DemoSite, demo, connectionId = DemoSite.id)
        if (screen != Screen.Posts && screen != Screen.Preview && screen != Screen.Edit) {
            addSite(session)
            return
        }
        work(
            load = { demo.list(1) to creationToken?.let(demo::createdPostId) },
            update = { (page, committedId) ->
                addSite(session)
                state = state.copy(screen = Screen.Posts, posts = page.posts, hasMore = page.hasMore)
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

    private fun addSite(session: SiteSession) {
        sessions.put(session)
        showDashboard(session)
    }

    private fun showDashboard(session: SiteSession?) {
        state = PostingState(
            screen = if (session == null) Screen.Connect else Screen.Dashboard,
            sites = sessions.summaries,
            site = session?.summary,
            connectionId = session?.connectionId,
            canManageSite = session?.canManageSite == true,
            hasAccountSettings = session?.preferences != null,
        )
    }

    fun selectSite(id: String) {
        if (!state.busy) sessions[id]?.let(::showDashboard)
    }

    fun showSites() = navigate(Screen.Sites)

    fun showConnect() = navigate(Screen.Connect)

    fun showMe() = navigate(Screen.Me)

    fun showAppSettings() = navigate(Screen.AppSettings)

    fun changeAppearance(value: AppAppearance) {
        appearance = value
        appPreferences.edit().putString("appearance", value.name).apply()
    }

    fun disconnect() {
        if (state.busy) return
        val id = state.site?.id ?: return
        showDashboard(sessions.remove(id))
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

    fun saveSiteSettings(updated: SiteSettings) {
        val session = activeSession ?: return
        val preferences = session.preferences ?: return
        val previous = state.siteSettings ?: return
        work({ preferences.saveSettings(previous, updated) }) {
            updateSiteSettings(session, it)
            state = state.copy(screen = Screen.Dashboard, siteSettings = null)
        }
    }

    private fun updateSiteSettings(session: SiteSession, settings: SiteSettings) {
        val site = session.summary.copy(label = settings.title.ifBlank { checkNotNull(session.summary.address) })
        sessions.put(session.copy(summary = site))
        state = state.copy(site = site, sites = sessions.summaries, siteSettings = settings)
    }

    fun showAccountSettings() {
        if (state.busy || activeSession?.preferences == null) return
        state = state.copy(screen = Screen.AccountSettings, account = null, error = null)
        loadAccount()
    }

    fun loadAccount() {
        val preferences = activeSession?.preferences ?: return
        work(preferences::account) { state = state.copy(account = it) }
    }

    fun saveAccount(updated: SiteAccount) {
        val preferences = activeSession?.preferences ?: return
        val previous = state.account ?: return
        work({ preferences.saveAccount(previous, updated) }) {
            state = state.copy(screen = Screen.Me, account = it)
        }
    }

    fun showPosts() {
        if (state.busy || activeSession == null) return
        navigate(Screen.Posts)
        loadPosts()
    }

    private fun navigate(screen: Screen) {
        if (!state.busy) state = state.copy(screen = screen, error = null)
    }

    fun loadPosts(more: Boolean = false) {
        val posts = activeSession?.posts ?: return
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
        val posts = activeSession?.posts ?: return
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
        val posts = activeSession?.posts ?: return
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
            Screen.Connect -> state.copy(screen = if (state.sites.isEmpty()) Screen.Connect else Screen.Sites, error = null)
            Screen.Sites -> state.copy(screen = Screen.Dashboard, error = null)
            Screen.Dashboard -> state
            Screen.Me -> state.copy(screen = if (state.site == null) Screen.Connect else Screen.Dashboard, error = null)
            Screen.AccountSettings, Screen.AppSettings -> state.copy(screen = Screen.Me, error = null)
            Screen.Posts, Screen.SiteSettings -> state.copy(
                screen = Screen.Dashboard,
                posts = emptyList(),
                page = 1,
                hasMore = false,
                siteSettings = null,
                error = null,
            )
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
