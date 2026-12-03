package org.wordpress.android.port

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.text.HtmlCompat
import java.io.IOException
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

@Composable
internal fun ReaderScreen(
    reader: ReaderViewModel,
    close: () -> Unit,
    accessToken: (() -> String)? = null,
    onReblog: ((ReaderPost) -> Unit)? = null,
) {
    val articleLocation = rememberSaveable(
        reader,
        saver = Saver(save = { reader.saveArticleLocation() ?: it.value }, restore = { mutableStateOf<Bundle?>(it) }),
    ) { mutableStateOf<Bundle?>(null) }
    LaunchedEffect(reader, accessToken) {
        val token = accessToken?.let { readToken ->
            withContext(Dispatchers.IO) {
                try {
                    readToken()
                } catch (_: IOException) {
                    null
                }
            }
        }
        reader.start(token, articleLocation.value)
        articleLocation.value = null
    }
    val state = reader.state
    var commentsPostKey by rememberSaveable { mutableStateOf<String?>(null) }
    val back = { if (!reader.back()) close() }
    BackHandler(onBack = back)
    val feedScroll = key(state.feed) { rememberLazyListState() }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(back, enabled = !state.updating) { Text("Back") }
            Text(
                "Reader",
                modifier = Modifier.weight(1f).padding(start = 8.dp),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            if (state.article == null && state.feed != ReaderFeed.TagPicker && state.feed != ReaderFeed.SearchPicker &&
                (state.feed != ReaderFeed.Saved || state.signedIn)
            ) {
                TextButton({ reader.load() }, enabled = !state.loading) { Text("Refresh") }
            }
        }
        HorizontalDivider()
        val article = state.article
        if (article != null) {
            ReaderArticle(article, state, reader, onReblog) { commentsPostKey = article.key }
        } else {
            ReaderFeedPicker(state.feed, state.followedTags.orEmpty(), reader::select)
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(state = feedScroll, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                state.feedActionError?.let { error ->
                    item { Text(error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
                }
                if (state.offline) {
                    item {
                        Text("No internet connection. Some content may be unavailable while offline.", Modifier.padding(16.dp))
                    }
                } else if (state.error != null) {
                    item { Text(state.error, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
                } else if (!state.loading && state.posts.isEmpty() && state.sites.isEmpty() && state.lists.isEmpty() &&
                    state.interests.isEmpty()
                ) {
                    item {
                        Text(
                            when (state.feed) {
                                ReaderFeed.Saved -> if (state.signedIn) "No saved articles."
                                    else "No saved articles. Save an article to read it on this device."
                                ReaderFeed.Liked -> "You haven’t liked any articles yet."
                                ReaderFeed.Following -> "No articles from followed sites yet."
                                ReaderFeed.TagPicker -> "Enter a tag to browse articles."
                                ReaderFeed.SearchPicker -> "Search for posts or sites."
                                is ReaderFeed.Search -> "No search results."
                                ReaderFeed.Subscriptions -> "You haven’t subscribed to any sites yet."
                                ReaderFeed.Lists -> "No Reader lists."
                                ReaderFeed.Interests -> "No interests found."
                                else -> "No articles found."
                            },
                            Modifier.padding(16.dp),
                        )
                        if (state.feed == ReaderFeed.Following) {
                            TextButton({ reader.select(ReaderFeed.Discover) }, Modifier.padding(horizontal = 8.dp)) {
                                Text("Explore Discover")
                            }
                        }
                    }
                }
                items(state.sites) { site ->
                    TextButton({ reader.openStream(ReaderFeed.Site(site)) }, Modifier.padding(horizontal = 8.dp)) {
                        Text(readerText(site.title).ifBlank { "Untitled site" })
                    }
                }
                items(state.lists) { list ->
                    TextButton({ reader.openStream(ReaderFeed.ListStream(list)) }, Modifier.padding(horizontal = 8.dp)) {
                        Text(readerText(list.title).ifBlank { list.slug })
                    }
                }
                if (state.feed == ReaderFeed.Interests) {
                    items(state.interests, key = ReaderTag::slug) { interest ->
                        val followed = state.followedTags?.any { it.slug == interest.slug } == true
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ reader.select(ReaderFeed.Tag(interest.slug)) }, Modifier.weight(1f)) {
                                Text(readerText(interest.title).ifBlank { interest.slug })
                            }
                            TextButton({ reader.toggleTag(interest) }, enabled = !state.loadingTags && state.followedTags != null) {
                                Text(if (followed) "Unfollow" else "Follow")
                            }
                        }
                    }
                }
                if (state.signedIn && (state.feed == ReaderFeed.TagPicker || state.feed is ReaderFeed.Tag ||
                        state.feed == ReaderFeed.Interests)
                ) {
                    if (state.loadingTags) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    state.tagError?.let { error ->
                        item {
                            Text(error, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
                            TextButton(reader::loadTags) { Text("Reload followed tags") }
                        }
                    }
                    val tag = (state.feed as? ReaderFeed.Tag)?.let { ReaderTag(it.slug, it.slug) }
                    val followedTags = state.followedTags
                    if (followedTags != null && tag != null && state.error == null && !state.loading) {
                        item {
                            val followed = followedTags.any { it.slug == tag.slug }
                            TextButton({ reader.toggleTag(tag) }, enabled = !state.loadingTags) {
                                Text(if (followed) "Unfollow tag" else "Follow tag")
                            }
                        }
                    } else if (state.feed == ReaderFeed.TagPicker && !followedTags.isNullOrEmpty()) {
                        item { Text("Followed tags", Modifier.padding(horizontal = 16.dp)) }
                        items(followedTags, key = { "tag:${it.slug}" }) { followed ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton({ reader.select(ReaderFeed.Tag(followed.slug)) }, Modifier.weight(1f)) {
                                    Text(followed.title.ifBlank { followed.slug })
                                }
                                TextButton({ reader.toggleTag(followed) }, enabled = !state.loadingTags) {
                                    Text("Unfollow")
                                }
                            }
                        }
                    }
                }
                items(state.posts, key = ReaderPost::key) { post ->
                    ReaderCard(post, state, reader, onReblog) { commentsPostKey = post.key }
                }
                if (state.next != null) {
                    item {
                        TextButton({ reader.load(more = true) }, Modifier.padding(horizontal = 8.dp), enabled = !state.loading) {
                            Text("Load more")
                        }
                    }
                }
            }
        }
    }
    val commentsPost = commentsPostKey?.let { postKey ->
        state.article?.takeIf { it.key == postKey } ?: state.posts.firstOrNull { it.key == postKey }
    }
    if (commentsPost != null) {
        ReaderCommentsDialog(commentsPost, reader) { commentsPostKey = null }
    }
}

@Composable
private fun ReaderCommentsDialog(post: ReaderPost, reader: ReaderViewModel, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var comments by remember { mutableStateOf(emptyList<ReaderComment>()) }
    var page by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var posting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var draft by rememberSaveable { mutableStateOf("") }
    var replyTo by rememberSaveable { mutableStateOf<Long?>(null) }
    var replyAuthor by rememberSaveable { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(post.key, page, refresh) {
        loading = true
        error = null
        try {
            val result = reader.comments(post, page)
            val previousIds = if (page == 1) emptySet() else comments.map(ReaderComment::id).filter { it > 0 }.toSet()
            val added = result.items.filterNot { it.id in previousIds }
            comments = if (page == 1) added else comments + added
            hasMore = result.hasMore && added.isNotEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Couldn’t load comments."
        } finally {
            loading = false
        }
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Comments") },
        text = {
            Column {
                if (loading || posting) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (error == "Couldn’t load comments.") {
                    TextButton({ refresh++ }) { Text("Retry comments") }
                }
                if (!loading && error == null && comments.isEmpty()) Text("No comments yet.")
                val displayedComments = comments
                val depths = remember(displayedComments) { displayedComments.threadDepths() }
                val canPost = post.commentsOpen && reader.state.signedIn
                LazyColumn(Modifier.heightIn(max = 200.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(displayedComments) { index, comment ->
                        val author = readerText(comment.author).ifBlank { "Anonymous" }
                        Column(Modifier.padding(start = (depths[index].coerceAtMost(4) * 12).dp)) {
                            Text(author, fontWeight = FontWeight.Bold)
                            Text(readerText(comment.html))
                            if (canPost && comment.id > 0) TextButton(
                                onClick = {
                                    replyTo = comment.id
                                    replyAuthor = author
                                },
                                enabled = !posting,
                            ) { Text("Reply to $author") }
                        }
                    }
                    if (!loading && error == null && hasMore) item {
                        TextButton({ page++ }) { Text("Load more comments") }
                    }
                }
                if (canPost) {
                    if (replyTo != null) TextButton(
                        onClick = { replyTo = null },
                        enabled = !posting,
                    ) { Text("Cancel reply to $replyAuthor") }
                    OutlinedTextField(draft, { draft = it }, enabled = !posting,
                        label = { Text(if (replyTo == null) "Write a comment" else "Reply to $replyAuthor") })
                }
            }
        },
        confirmButton = {
            if (post.commentsOpen && reader.state.signedIn) {
                TextButton(enabled = draft.isNotBlank() && !posting && !loading, onClick = {
                    posting = true
                    error = null
                    scope.launch {
                        try {
                            reader.addComment(post, draft.trim(), replyTo)
                            draft = ""
                            replyTo = null
                            page = 1
                            refresh++
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            error = "Couldn’t post your comment."
                        } finally {
                            posting = false
                        }
                    }
                }) { Text(if (replyTo == null) "Post comment" else "Post reply") }
            }
        },
        dismissButton = { TextButton(dismiss) { Text("Close") } },
    )
}

@Composable
private fun ReaderFeedPicker(feed: ReaderFeed, followedTags: List<ReaderTag>, select: (ReaderFeed) -> Unit) {
    val showTags = feed == ReaderFeed.TagPicker || feed is ReaderFeed.Tag
    val showSearch = feed == ReaderFeed.SearchPicker || feed is ReaderFeed.Search
    val showDiscover = feed == ReaderFeed.Discover || feed is ReaderFeed.DiscoverStream || feed == ReaderFeed.Interests
    var tag by rememberSaveable { mutableStateOf((feed as? ReaderFeed.Tag)?.slug.orEmpty()) }
    var query by rememberSaveable { mutableStateOf((feed as? ReaderFeed.Search)?.query.orEmpty()) }
    var searchSites by rememberSaveable { mutableStateOf((feed as? ReaderFeed.Search)?.sites == true) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for ((label, stream) in listOf(
            "Discover" to ReaderFeed.Discover, "Following" to ReaderFeed.Following,
            "Liked" to ReaderFeed.Liked, "Saved" to ReaderFeed.Saved,
        )) {
            FilterChip(feed == stream || stream == ReaderFeed.Discover && showDiscover, { select(stream) }, { Text(label) })
        }
        FilterChip(showTags, { select(if (showTags) ReaderFeed.Discover else ReaderFeed.TagPicker) }, { Text("Tags") })
        FilterChip(showSearch, { select(if (showSearch) ReaderFeed.Discover else ReaderFeed.SearchPicker) }, { Text("Search") })
        FilterChip(feed == ReaderFeed.Subscriptions, { select(ReaderFeed.Subscriptions) }, { Text("Subscriptions") })
        FilterChip(feed == ReaderFeed.Lists || feed is ReaderFeed.ListStream, { select(ReaderFeed.Lists) }, { Text("Lists") })
    }
    if (showDiscover) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(feed == ReaderFeed.Discover, { select(ReaderFeed.Discover) }, { Text("For You") })
            for (channel in ReaderDiscoverChannel.entries) {
                val stream = ReaderFeed.DiscoverStream(channel)
                FilterChip(feed == stream, { select(stream) }, { Text(channel.label) })
            }
            FilterChip(feed == ReaderFeed.Interests, { select(ReaderFeed.Interests) }, { Text("Interests") })
            for (tag in followedTags.filterNot { it.slug == "dailyprompt" }) {
                FilterChip(false, { select(ReaderFeed.Tag(tag.slug)) }, { Text(readerText(tag.title).ifBlank { tag.slug }) })
            }
        }
    }
    if (feed is ReaderFeed.Site) {
        Text(readerText(feed.site.title), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
    }
    if (feed is ReaderFeed.ListStream) {
        Text(readerText(feed.list.title), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleMedium)
    }
    if (showSearch) {
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((label, sites) in listOf("Posts" to false, "Sites" to true)) {
                FilterChip(searchSites == sites, {
                    searchSites = sites
                    if (feed is ReaderFeed.Search) select(feed.copy(sites = sites))
                }, { Text(label) })
            }
        }
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it }, Modifier.weight(1f), label = { Text("Search Reader") }, singleLine = true)
            TextButton({ select(ReaderFeed.Search(query.trim(), searchSites)) }, enabled = query.isNotBlank()) {
                Text("Go")
            }
        }
    }
    if (showTags) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                tag, { tag = it }, Modifier.weight(1f),
                label = { Text("Tag") }, singleLine = true,
            )
            TextButton(
                { select(ReaderFeed.Tag(tag.trim().lowercase().replace(Regex("\\s+"), "-"))) },
                enabled = tag.isNotBlank(),
            ) { Text("Browse") }
        }
    }
}

@Composable
private fun ReaderCard(
    post: ReaderPost,
    state: ReaderState,
    reader: ReaderViewModel,
    onReblog: ((ReaderPost) -> Unit)?,
    showComments: () -> Unit,
) {
    Card(Modifier.padding(horizontal = 16.dp).fillMaxWidth()) {
        val site = post.readerSite
        ReaderSiteHeading(post, onClick = site?.let { { reader.openStream(ReaderFeed.Site(it)) } })
        Column(Modifier.clickable(enabled = !state.updating, role = Role.Button) { reader.open(post) }) {
            ReaderImage(post.image)
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    readerText(post.titleHtml).ifBlank { "Untitled article" },
                    style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                if (post.excerptHtml.isNotBlank()) {
                    Text(readerText(post.excerptHtml), maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                ReaderByline(post, showTime = false)
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
            if (state.signedIn && !post.isPrivate && onReblog != null) {
                TextButton({ onReblog(post) }, enabled = !state.updating) { Text("Reblog") }
            }
            if (post.canReadComments) TextButton(showComments) { Text("Comments (${post.commentCount})") }
            if (state.signedIn && post.canLike) TextButton({ reader.toggleLike(post) }, enabled = !state.updating) {
                Text(if (post.liked) "Unlike (${post.likeCount})" else "Like (${post.likeCount})")
            }
            if (state.signedIn || !post.isPrivate) TextButton(
                { reader.toggleSave(post) },
                enabled = !state.updating && (!state.signedIn || state.accountKeys != null),
            ) {
                Text(
                    when {
                        state.isSaved(post) -> "Remove save"
                        state.signedIn && state.accountKeys == null -> "Bookmark"
                        else -> "Save"
                    },
                )
            }
            if (state.signedIn && post.canFollow) {
                var more by rememberSaveable { mutableStateOf(false) }
                Box {
                    TextButton({ more = true }, enabled = !state.updating) { Text("More") }
                    DropdownMenu(more, { more = false }) {
                        DropdownMenuItem(
                            text = { Text(if (post.following) "Unfollow site" else "Follow site") },
                            onClick = {
                                more = false
                                reader.toggleFollow(post)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderSiteHeading(post: ReaderPost, onClick: (() -> Unit)?) {
    val label: @Composable () -> Unit = {
        ReaderImage(post.siteIcon, Modifier.size(24.dp).clip(CircleShape))
        Text(readerText(post.siteNameHtml), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
    if (onClick != null) {
        TextButton(onClick, Modifier.padding(horizontal = 4.dp)) { label() }
    } else {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { label() }
    }
}

@Composable
private fun ReaderByline(post: ReaderPost, showTime: Boolean) {
    val locale = LocalConfiguration.current.locales[0]
    val byline = buildList {
        val author = readerText(post.authorNameHtml)
        if (author.isNotBlank()) add("By $author")
        post.publishedAt?.let {
            val formatter = if (showTime) DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            else DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            add(it.format(formatter.withLocale(locale)))
        }
    }.joinToString(" · ")
    if (byline.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (showTime) ReaderImage(post.authorAvatar, Modifier.size(24.dp).clip(CircleShape))
            Text(byline, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ReaderArticle(
    post: ReaderPost,
    state: ReaderState,
    reader: ReaderViewModel,
    onReblog: ((ReaderPost) -> Unit)?,
    showComments: () -> Unit,
) {
    val context = LocalContext.current
    val related by produceState(emptyList<ReaderRelatedPost>(), post.key, state.signedIn) {
        value = emptyList()
        try {
            value = reader.relatedPosts(post)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            value = emptyList()
        }
    }
    val preferences = remember(context) { context.getSharedPreferences("reader_display", Context.MODE_PRIVATE) }
    var zoom by remember { mutableIntStateOf(preferences.getInt("zoom", 100).coerceIn(80, 180)) }
    var serif by remember { mutableStateOf(preferences.getBoolean("serif", true)) }
    var dark by remember { mutableStateOf(preferences.getBoolean("dark", false)) }
    Column(Modifier.fillMaxSize()) {
        ReaderSiteHeading(post, post.readerSite?.let { site -> { reader.openStream(ReaderFeed.Site(site)) } })
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(readerText(post.titleHtml).ifBlank { "Untitled article" }, style = MaterialTheme.typography.headlineSmall,
                maxLines = 4, overflow = TextOverflow.Ellipsis)
            ReaderByline(post, showTime = true)
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
            val canUpdate = state.signedIn && !state.updating && !state.loadingArticle
            if (state.signedIn && !post.isPrivate && onReblog != null) {
                TextButton({ onReblog(post) }, enabled = canUpdate) { Text("Reblog") }
            }
            if (post.canLike) TextButton({ reader.toggleLike(post) }, enabled = canUpdate) {
                Text(if (post.liked) "Unlike (${post.likeCount})" else "Like (${post.likeCount})")
            }
            if (post.canFollow) TextButton({ reader.toggleFollow(post) }, enabled = canUpdate) {
                Text(if (post.following) "Unfollow site" else "Follow site")
            }
            if (state.signedIn || !post.isPrivate) TextButton(
                { reader.toggleSave(post) },
                enabled = !state.updating && !state.loadingArticle && (!state.signedIn || state.accountKeys != null),
            ) {
                Text(if (state.isSaved(post)) "Remove save" else "Save")
            }
            if (webUrl(post.url)) TextButton({ openReaderLink(context, post.url) }) { Text("Open original") }
            if (post.canReadComments) TextButton(showComments) { Text("Comments (${post.commentCount})") }
            ReaderArticleMenu(context, post,
                larger = if (zoom < 180) ({
                    zoom += 20
                    preferences.edit().putInt("zoom", zoom).apply()
                }) else null,
                smaller = if (zoom > 80) ({
                    zoom -= 20
                    preferences.edit().putInt("zoom", zoom).apply()
                }) else null,
                toggleFont = {
                    serif = !serif
                    preferences.edit().putBoolean("serif", serif).apply()
                },
                toggleTheme = {
                    dark = !dark
                    preferences.edit().putBoolean("dark", dark).apply()
                },
            )
        }
        if (!state.signedIn && (post.canLike || post.canFollow)) {
            Text("Sign in to WordPress.com to like or follow.", Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                style = MaterialTheme.typography.bodySmall)
        }
        if (state.loadingArticle || state.updating) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.articleError?.let {
            Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
        }
        val content = post.articleHtml
        if (content.isNotBlank() || !state.loadingArticle) {
            val (initialScrollY, onScroll) = reader.articleScroll(post)
            ReaderArticleBody(
                post, content, related, zoom, serif, dark, Modifier.fillMaxWidth().weight(1f),
                initialScrollY = initialScrollY,
                onScroll = onScroll,
                openTag = { reader.openStream(ReaderFeed.Tag(it)) },
                openRelated = reader::openRelated,
            )
        }
    }
}

@Composable
private fun ReaderArticleMenu(
    context: Context,
    post: ReaderPost,
    larger: (() -> Unit)?,
    smaller: (() -> Unit)?,
    toggleFont: () -> Unit,
    toggleTheme: () -> Unit,
) {
    var menuOpen by rememberSaveable(post.key) { mutableStateOf(false) }
    val shareable = webUrl(post.url)
    if (shareable) {
        TextButton({
            val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, post.url)
            context.startActivity(Intent.createChooser(share, null))
        }) { Text("Share") }
    }
    Box {
        TextButton({ menuOpen = true }) { Text("More") }
        DropdownMenu(menuOpen, { menuOpen = false }) {
            if (shareable) {
                DropdownMenuItem(text = { Text("Copy link") }, onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Article link", post.url))
                    menuOpen = false
                })
            }
            DropdownMenuItem(text = { Text("Larger text") }, enabled = larger != null, onClick = { larger?.invoke() })
            DropdownMenuItem(text = { Text("Smaller text") }, enabled = smaller != null, onClick = { smaller?.invoke() })
            DropdownMenuItem(text = { Text("Switch font") }, onClick = toggleFont)
            DropdownMenuItem(text = { Text("Switch light/dark theme") }, onClick = toggleTheme)
        }
    }
}

@Composable
private fun ReaderArticleBody(
    post: ReaderPost,
    content: String,
    related: List<ReaderRelatedPost>,
    zoom: Int,
    serif: Boolean,
    dark: Boolean,
    modifier: Modifier,
    initialScrollY: Int,
    onScroll: (Int) -> Unit,
    openTag: (String) -> Unit,
    openRelated: (ReaderPost) -> Unit,
) {
    var savedScrollY by rememberSaveable(post.key) { mutableIntStateOf(initialScrollY) }
    var selectedPhotoIndex by rememberSaveable(post.key, post.url, content) { mutableIntStateOf(-1) }
    val markup = remember(content, post.url) {
        ReaderArticleMarkup(content.ifBlank { "<p>No article content is available.</p>" }, post.url)
    }
    val currentOpenTag by rememberUpdatedState(openTag)
    val currentOpenRelated by rememberUpdatedState(openRelated)
    val extras = remember(post.key, post.tags, related) { ReaderArticleExtras(post, related) }
    val font = if (serif) "serif" else "sans-serif"
    val background = if (dark) "#162332" else "#ffffff"
    val foreground = if (dark) "#f7f9fc" else "#162332"
    val link = if (dark) "#99caff" else "#145da0"
    key(post.key, post.url, content, serif, dark, extras) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                WebView(context).apply {
                    var trackingScroll = false
                    setOnScrollChangeListener { _, _, y, _, _ ->
                        if (trackingScroll) {
                            savedScrollY = y
                            onScroll(y)
                        }
                    }
                    settings.javaScriptEnabled = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                                override fun onComplete(requestId: Long) {
                                    if (trackingScroll) return
                                    view.scrollTo(0, savedScrollY)
                                    trackingScroll = true
                                }
                            })
                        }

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (request.isForMainFrame && request.hasGesture()) {
                                val target = request.url.toString()
                                val tag = extras.tags[target]
                                val relatedPost = extras.posts[target]
                                when {
                                    tag != null -> currentOpenTag(tag)
                                    relatedPost != null -> currentOpenRelated(relatedPost)
                                    target in markup.photos -> selectedPhotoIndex = markup.photos.keys.indexOf(target)
                                    else -> openReaderLink(context, target)
                                }
                            }
                            return true
                        }
                    }
                    loadDataWithBaseURL(
                        post.url.takeIf(::webUrl),
                        """<!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1">
                        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src https:; style-src 'unsafe-inline'; form-action 'none'; base-uri 'none'">
                        <style>body { overflow-wrap: anywhere; margin: 16px; font: 18px/1.55 $font; color: $foreground; background: $background; }
                        img, video { max-width: 100%; height: auto; } figure { margin: 16px 0; }
                        pre, table { max-width: 100%; overflow: auto; } a { color: $link; }
                        .reader-tag { border: 1px solid; border-radius: 1em; display: inline-block; margin: .2em; padding: .2em .6em; }
                        .reader-tag-overflow { display: inline; }
                        .reader-tag-overflow summary { cursor: pointer; }
                        .reader-tag-hide, .reader-tag-overflow[open] .reader-tag-show { display: none; }
                        .reader-tag-overflow[open] .reader-tag-hide { display: inline; }
                        .reader-related { display: block; margin: 1em 0; } .reader-related img { max-height: 9em; display: block; }
                        .reader-related p { margin: .25em 0; }</style>
                        </head><body>${markup.html}
                        ${extras.html}</body></html>""",
                        "text/html", "UTF-8", null,
                    )
                }
            },
            update = { it.settings.textZoom = zoom },
            onRelease = { it.destroy() },
        )
    }
    if (selectedPhotoIndex >= 0) {
        markup.photos.values.elementAtOrNull(selectedPhotoIndex)?.let { selection ->
            ReaderPhotoViewer(selection) { selectedPhotoIndex = -1 }
        }
    }
}

@Composable
private fun ReaderImage(url: String, modifier: Modifier = Modifier.fillMaxWidth().height(164.dp)) {
    val image by produceState<ImageBitmap?>(null, url) {
        value = null
        val source = url.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return@produceState
        value = withContext(Dispatchers.IO) {
            try {
                readerImages.newCall(Request.Builder().url(source).build()).execute().use { response ->
                    val body = response.body ?: return@use null
                    if (!response.isSuccessful || body.source().request(4L * 1024 * 1024 + 1)) return@use null
                    val bytes = body.source().readByteArray()
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    if (options.outWidth <= 0 || options.outHeight <= 0) return@use null
                    options.inJustDecodeBounds = false
                    options.inSampleSize = 1
                    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 1024) options.inSampleSize *= 2
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }
    image?.let {
        Image(it, contentDescription = null, modifier, contentScale = ContentScale.Crop)
    }
}

private val readerImages = OkHttpClient.Builder().followSslRedirects(false).build()

private fun readerText(html: String): String = HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim()

private fun webUrl(url: String): Boolean = url.toHttpUrlOrNull()?.let { it.username.isEmpty() && it.password.isEmpty() } == true

private fun openReaderLink(context: Context, url: String) {
    if (!webUrl(url)) return
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    } catch (_: ActivityNotFoundException) {
        return
    }
}
