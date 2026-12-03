package org.wordpress.android.port

import android.app.Application
import android.net.ConnectivityManager
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class ReaderState(
    val feed: ReaderFeed = ReaderFeed.Discover,
    val posts: List<ReaderPost> = emptyList(),
    val sites: List<ReaderSite> = emptyList(),
    val lists: List<ReaderList> = emptyList(),
    val interests: List<ReaderTag> = emptyList(),
    val followedTags: List<ReaderTag>? = null,
    val loadingTags: Boolean = false,
    val tagError: String? = null,
    val next: String? = null,
    val article: ReaderPost? = null,
    val articleParents: List<ReaderPost> = emptyList(),
    val loading: Boolean = false,
    val loadingArticle: Boolean = false,
    val updating: Boolean = false,
    val signedIn: Boolean = false,
    val error: String? = null,
    val offline: Boolean = false,
    val articleError: String? = null,
    val feedActionError: String? = null,
    val savedKeys: Set<String> = emptySet(),
    val accountKeys: Set<ReaderSaveKey>? = null,
) {
    fun accountSaveKey(post: ReaderPost): ReaderSaveKey? {
        val keys = accountKeys.orEmpty()
        return listOf(post.saveKey, ReaderSaveKey.Item(post.feedItemId), ReaderSaveKey.Url(post.url))
            .firstOrNull { it in keys }
    }

    fun isSaved(post: ReaderPost): Boolean = if (signedIn) {
        accountSaveKey(post) != null
    } else {
        post.key in savedKeys
    }
}

internal class ReaderViewModel(
    application: Application,
    private val api: ReaderApi,
    private val networkAvailable: () -> Boolean = {
        application.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
    },
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, ReaderApi())

    private val preferences = application.getSharedPreferences("reader_saved_posts", 0)
    private var saved = runCatching {
        JSONArray(preferences.getString("posts", "[]")).readerObjects().mapNotNull(ReaderPost::fromJson)
    }.getOrDefault(emptyList())
    private var token: String? = null
    private var initialized = false
    private var feedJob: Job? = null
    private var articleJob: Job? = null
    private var actionJob: Job? = null
    private var tagsJob: Job? = null
    private val previousStreams = ArrayDeque<ReaderState>()
    private data class ArticleScrollKey(val streamDepth: Int, val articleDepth: Int, val postKey: String)
    private val articleScrollPositions = mutableMapOf<ArticleScrollKey, Int>()

    var state by mutableStateOf(ReaderState(savedKeys = saved.map(ReaderPost::key).toSet()))
        private set

    fun start(accessToken: String?, articleLocation: Bundle? = null) {
        val nextToken = accessToken?.takeIf(String::isNotBlank)
        if (initialized && token == nextToken) return
        val restore = articleLocation?.takeUnless { initialized || it.getBoolean("signedIn") != (nextToken != null) }
        initialized = true
        token = nextToken
        actionJob?.cancel()
        tagsJob?.cancel()
        state = state.copy(updating = false, signedIn = token != null, accountKeys = null,
            followedTags = null, loadingTags = false, tagError = null)
        select(restore?.getBundle("feed")?.readerFeed() ?: state.feed)
        if (restore != null) {
            val reference = restore.getString("post")?.let { ReaderPost.fromJson(JSONObject(it)) }
            val localArticle = if (token == null) saved.firstOrNull { it.key == reference?.key } else null
            val remoteArticle = reference?.takeIf { if (it.isExternal) it.feedId > 0 else it.siteId > 0 }
            if (localArticle != null) {
                showArticle(localArticle, emptyList(), refresh = remoteArticle != null && networkAvailable())
            } else {
                remoteArticle?.let(::open)
            }
        }
    }

    fun saveArticleLocation(): Bundle? = state.article?.let { article ->
        val reference = JSONObject()
            .put("ID", article.id)
            .put("site_ID", article.siteId)
            .put("feed_ID", article.feedId)
            .put("feed_item_ID", article.feedItemId)
            .put("URL", article.url.takeIf { it.length <= 2048 })
            .put("is_external", article.isExternal)
            .put("site_is_private", article.isPrivate)
            .put("use_excerpt", article.useExcerpt)
        Bundle().apply {
            putString("post", reference.toString())
            putBundle("feed", state.feed.savedLocation())
            putBoolean("signedIn", state.signedIn)
        }
    }

    fun select(feed: ReaderFeed) {
        previousStreams.clear()
        articleScrollPositions.clear()
        showFeed(feed)
    }

    fun articleScroll(post: ReaderPost): Pair<Int, (Int) -> Unit> {
        val key = ArticleScrollKey(previousStreams.size, state.articleParents.size, post.key)
        return (articleScrollPositions[key] ?: 0) to { articleScrollPositions[key] = it }
    }

    private fun forgetArticleScroll() {
        state.article?.let {
            articleScrollPositions.remove(ArticleScrollKey(previousStreams.size, state.articleParents.size, it.key))
        }
    }

    fun openStream(feed: ReaderFeed) {
        if (state.updating) return
        val current = state.feed
        if (current == feed || current is ReaderFeed.Site && feed is ReaderFeed.Site && current.site.path == feed.site.path) {
            if (state.article != null) closeArticle()
            return
        }
        previousStreams.addLast(state)
        showFeed(feed)
    }

    private fun showFeed(feed: ReaderFeed) {
        articleJob?.cancel()
        state = state.copy(
            feed = feed, posts = emptyList(), sites = emptyList(), lists = emptyList(), interests = emptyList(),
            next = null, article = null, articleParents = emptyList(),
            error = null, offline = false, articleError = null, feedActionError = null, loadingArticle = false,
        )
        load()
    }

    fun load(more: Boolean = false) {
        if (more && (state.next == null || state.loading)) return
        feedJob?.cancel()
        val feed = state.feed
        if (feed == ReaderFeed.TagPicker || feed is ReaderFeed.Tag || feed == ReaderFeed.Interests ||
            feed == ReaderFeed.Discover || feed is ReaderFeed.DiscoverStream
        ) {
            if (state.followedTags == null && !state.loadingTags) loadTags()
        }
        if (feed == ReaderFeed.TagPicker || feed == ReaderFeed.SearchPicker) {
            state = state.copy(loading = false)
            return
        }
        if (feed == ReaderFeed.Saved && token == null) {
            state = state.copy(posts = saved, next = null, loading = false, error = null)
            return
        }
        if (feed.requiresAccount && token == null) {
            state = state.copy(loading = false, error = ReaderSignInRequired().message)
            return
        }
        val accessToken = token
        val cursor = if (more) state.next else null
        val needsKeys = accessToken != null && (state.accountKeys == null || feed == ReaderFeed.Saved && !more)
        state = state.copy(
            loading = true, error = null, offline = false, feedActionError = null,
            accountKeys = if (needsKeys) null else state.accountKeys,
        )
        feedJob = viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) { api.page(feed, accessToken, cursor) }
                val posts = if (more) state.posts + page.posts else page.posts
                val sites = if (more) state.sites + page.sites else page.sites
                state = state.copy(loading = false, posts = posts.distinctBy(ReaderPost::key), sites = sites.distinct(),
                    lists = page.lists, interests = page.interests, next = page.next)
                if (needsKeys) {
                    try {
                        val keys = withContext(Dispatchers.IO) { api.savedKeys(accessToken) }
                        if (state.accountKeys == null && state.article == null) state = state.copy(accountKeys = keys)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (state.accountKeys == null && state.article == null) {
                            state = state.copy(feedActionError = error.readerMessage("Couldn’t load bookmarks. Refresh to try again."))
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val offline = error is IOException && !networkAvailable()
                state = state.copy(
                    loading = false,
                    offline = offline,
                    error = error.readerMessage("Couldn’t load this feed. Try again.").takeUnless { offline },
                )
            }
        }
    }

    fun loadTags() = updateTags { accessToken -> api.followedTags(accessToken) }

    fun toggleTag(tag: ReaderTag) {
        val tags = state.followedTags ?: return
        val follow = tags.none { it.slug == tag.slug }
        updateTags { accessToken ->
            api.setTagFollowed(tag.slug, follow, accessToken)
            if (follow) (tags + tag).sortedBy { it.title.lowercase() } else tags.filterNot { it.slug == tag.slug }
        }
    }

    private fun updateTags(action: (String) -> List<ReaderTag>) {
        val accessToken = token ?: return
        if (state.loadingTags) return
        state = state.copy(loadingTags = true, tagError = null)
        tagsJob = viewModelScope.launch {
            try {
                val tags = withContext(Dispatchers.IO) { action(accessToken) }
                state = state.copy(followedTags = tags, loadingTags = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state = state.copy(loadingTags = false, tagError = error.readerMessage("Couldn’t update followed tags."))
            }
        }
    }

    fun open(post: ReaderPost) = showArticle(post, emptyList())

    fun openRelated(post: ReaderPost) {
        if (state.updating) return
        val article = state.article ?: return
        if (post.key == article.key) return
        val following = article.following.takeIf { article.isSameFollowSite(post) }
        showArticle(post, state.articleParents + article, following)
    }

    private fun showArticle(
        post: ReaderPost,
        parents: List<ReaderPost>,
        following: Boolean? = null,
        refresh: Boolean = false,
    ) {
        articleJob?.cancel()
        val accessToken = token
        val openingAccountSave = state.feed == ReaderFeed.Saved && accessToken != null
        val needsArticle = refresh || openingAccountSave ||
            (if (post.useExcerpt) post.excerptHtml else post.contentHtml).isBlank()
        val needsKeys = accessToken != null && (openingAccountSave || state.accountKeys == null)
        state = state.copy(
            article = if (following != null) post.copy(following = following) else post,
            articleParents = parents,
            articleError = null,
            loadingArticle = needsArticle || needsKeys,
            accountKeys = if (needsKeys) null else state.accountKeys,
        )
        if (!state.loadingArticle) return
        articleJob = viewModelScope.launch {
            try {
                if (needsKeys) {
                    val keys = withContext(Dispatchers.IO) { api.savedKeys(accessToken) }
                    state = state.copy(accountKeys = keys)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state = state.copy(articleError = error.readerMessage("Couldn’t load your saved articles."))
            }
            try {
                if (needsArticle) {
                    val article = withContext(Dispatchers.IO) { api.detail(post, accessToken) }
                    val detail = post.withDetail(article)
                    state = state.copy(article = if (following != null) detail.copy(following = following) else detail)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                state = state.copy(articleError =
                    error.readerMessage("Couldn’t load the full article. You can try opening the original."))
            }
            state = state.copy(loadingArticle = false)
        }
    }

    fun back(): Boolean {
        if (state.updating) return true
        if (state.article != null) {
            state.articleParents.lastOrNull()?.let {
                forgetArticleScroll()
                showArticle(it, state.articleParents.dropLast(1))
                return true
            }
            closeArticle()
            return true
        }
        val parent = previousStreams.removeLastOrNull() ?: return false
        feedJob?.cancel()
        state = state.copy(
            feed = parent.feed, posts = parent.posts, sites = parent.sites, lists = parent.lists,
            interests = parent.interests, next = parent.next, loading = false,
            error = parent.error, offline = parent.offline, feedActionError = parent.feedActionError,
        )
        if (parent.loading && parent.posts.isEmpty() && parent.sites.isEmpty() &&
            parent.lists.isEmpty() && parent.interests.isEmpty()
        ) load()
        parent.article?.let { showArticle(it, parent.articleParents) }
        return true
    }

    private fun closeArticle() {
        articleJob?.cancel()
        articleScrollPositions.keys.removeAll { it.streamDepth == previousStreams.size }
        state = state.copy(article = null, articleParents = emptyList(), loadingArticle = false, articleError = null)
    }

    suspend fun comments(post: ReaderPost, page: Int): ReaderComments =
        withContext(Dispatchers.IO) { api.comments(post, token, page) }

    suspend fun relatedPosts(post: ReaderPost): List<ReaderRelatedPost> =
        withContext(Dispatchers.IO) { api.relatedPosts(post, token) }

    suspend fun addComment(post: ReaderPost, content: String, parentId: Long?) {
        val accessToken = token ?: throw ReaderSignInRequired()
        withContext(Dispatchers.IO) { api.addComment(post, accessToken, content, parentId) }
    }

    fun toggleSave(post: ReaderPost) {
        if (state.signedIn) {
            if (state.accountKeys == null) return
            val savedKey = state.accountSaveKey(post)
            val save = savedKey == null
            updateArticle { accessToken ->
                val key = withContext(Dispatchers.IO) { api.setSaved(savedKey ?: post.saveKey, save, accessToken) }
                val keys = state.accountKeys.orEmpty()
                state = state.copy(
                    accountKeys = if (save) keys + key else keys - setOfNotNull(key, savedKey),
                )
                if (!save) updateStreams { stream ->
                    if (stream.feed == ReaderFeed.Saved) stream.copy(posts = stream.posts.filterNot { it.key == post.key })
                    else stream
                }
            }
            return
        }
        if (post.isPrivate) return
        saved = if (post.key in state.savedKeys) saved.filterNot { it.key == post.key }
        else listOf(post.copy(liked = false, following = false)) + saved
        preferences.edit().putString("posts", JSONArray(saved.map(ReaderPost::toJson)).toString()).apply()
        state = state.copy(savedKeys = saved.map(ReaderPost::key).toSet())
        updateStreams { stream -> if (stream.feed == ReaderFeed.Saved) stream.copy(posts = saved) else stream }
    }

    fun toggleLike(post: ReaderPost) = updateArticle { accessToken ->
        val liked = !post.liked
        withContext(Dispatchers.IO) { api.setLiked(post, liked, accessToken) }
        updatePostStatus(
            matches = { it.key == post.key },
            removeFrom = ReaderFeed.Liked.takeUnless { liked },
        ) { it.copy(liked = liked, likeCount = (post.likeCount + if (liked) 1 else -1).coerceAtLeast(0)) }
    }

    fun toggleFollow(post: ReaderPost) = updateArticle { accessToken ->
        val following = !post.following
        withContext(Dispatchers.IO) { api.setFollowing(post, following, accessToken) }
        updatePostStatus({ post.isSameFollowSite(it) }, ReaderFeed.Following.takeUnless { following }) {
            it.copy(following = following)
        }
    }

    private fun ReaderPost.isSameFollowSite(other: ReaderPost): Boolean =
        canFollow && if (isExternal) other.isExternal && other.feedUrl == feedUrl
        else !other.isExternal && other.siteId == siteId

    private fun updatePostStatus(
        matches: (ReaderPost) -> Boolean,
        removeFrom: ReaderFeed?,
        update: (ReaderPost) -> ReaderPost,
    ) = updateStreams { stream ->
        stream.copy(
            article = stream.article?.let { if (matches(it)) update(it) else it },
            articleParents = stream.articleParents.map { if (matches(it)) update(it) else it },
            posts = stream.posts.mapNotNull {
                when {
                    !matches(it) -> it
                    stream.feed == removeFrom -> null
                    else -> update(it)
                }
            },
        )
    }

    private fun updateStreams(update: (ReaderState) -> ReaderState) {
        state = update(state)
        for (index in previousStreams.indices) {
            previousStreams[index] = update(previousStreams[index])
        }
    }

    private fun updateArticle(action: suspend (String) -> Unit) {
        if (state.updating || state.loadingArticle) return
        val accessToken = token ?: run {
            state = state.copy(articleError = ReaderSignInRequired().message)
            return
        }
        val fromFeed = state.article == null
        state = state.copy(updating = true, articleError = null, feedActionError = null)
        actionJob = viewModelScope.launch {
            try {
                action(accessToken)
                state = state.copy(updating = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = error.readerMessage("Couldn’t update this article. Try again.")
                state = state.copy(updating = false,
                    articleError = message.takeUnless { fromFeed },
                    feedActionError = message.takeIf { fromFeed })
            }
        }
    }
}

private fun Exception.readerMessage(fallback: String): String = when (this) {
    is ReaderSignInRequired, is ReaderTagNotFound -> message ?: fallback
    else -> fallback
}
