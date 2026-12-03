package org.wordpress.android.port

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.database.ContentObserver
import android.graphics.Color as AndroidColor
import android.icu.text.DateFormat
import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.TimeZone
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import java.time.ZoneOffset
import java.util.Date
import org.wordpress.android.port.editor.BlockEditorScreen

private const val DEMO_SCREEN = "demoScreen"
private const val DEMO_POST_ID = "demoPostId"
private const val DEMO_CREATION_TOKEN = "demoCreationToken"

class MainActivity : ComponentActivity() {
    private val posting by viewModels<PostingViewModel>()
    private val notifications by viewModels<NotificationsViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT))
        savedInstanceState?.getString(DEMO_SCREEN)?.let { name ->
            Screen.entries.firstOrNull { it.name == name }?.let { screen ->
                val postId = savedInstanceState.getLong(DEMO_POST_ID).takeIf { savedInstanceState.containsKey(DEMO_POST_ID) }
                posting.restoreDemo(screen, postId, savedInstanceState.getString(DEMO_CREATION_TOKEN))
            }
        }
        handleWordPressComCallback(intent)
        setContent {
            val screen = posting.state.screen
            SideEffect {
                val orientation = if (screen == Screen.Connect && resources.configuration.smallestScreenWidthDp < 600) {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
                if (requestedOrientation != orientation) requestedOrientation = orientation
            }
            WordPressApp(posting, notifications, ::openWordPressComSignIn)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleWordPressComCallback(intent)
    }

    private fun handleWordPressComCallback(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) intent.dataString?.let(posting::finishWordPressCom)
    }

    private fun openWordPressComSignIn() {
        val url = posting.startWordPressCom() ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url.toString())).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            posting.cancelWordPressCom("Install a web browser to sign in to WordPress.com.")
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val state = posting.state
        if (state.isDemo) {
            outState.putString(DEMO_SCREEN, state.screen.name)
            state.current?.let { outState.putLong(DEMO_POST_ID, it.id) }
            state.demoCreationToken?.let { outState.putString(DEMO_CREATION_TOKEN, it) }
        }
    }
}

private val WordPressColors = lightColorScheme(
    primary = Color(0xFF145DA0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD5E8FF),
    onPrimaryContainer = Color(0xFF123355),
    background = Color(0xFFF7F9FC),
    surface = Color(0xFFF7F9FC),
    onSurface = Color(0xFF162332),
    onSurfaceVariant = Color(0xFF415366),
)

@Composable
internal fun WordPressApp(
    posting: PostingViewModel,
    notifications: NotificationsViewModel,
    openWordPressComSignIn: () -> Unit,
) {
    val state = posting.state
    val clockPreference = rememberClockPreference()
    var showNotifications by rememberSaveable { mutableStateOf(false) }
    val fromSites = state.screen == Screen.WordPressComSites
    val inNotifications = showNotifications && (state.screen == Screen.Posts || fromSites)
    val openNotifications = { showNotifications = true }
    LaunchedEffect(inNotifications, state.isDemo, state.isWordPressCom) {
        if (inNotifications) {
            val accessToken = if (state.isWordPressCom) posting::readWordPressComToken else null
            notifications.enter(state.isDemo, accessToken)
        } else {
            notifications.close()
        }
    }
    fun backFromNotifications() {
        if (notifications.state.selected != null) notifications.back() else showNotifications = false
    }
    MaterialTheme(colorScheme = WordPressColors) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(
                modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().fillMaxSize()) {
                    AppHeader(state)
                    if (inNotifications) {
                        NotificationsScreen(
                            notifications,
                            if (fromSites) R.string.notifications_back_sites else R.string.notifications_back_posts,
                            ::backFromNotifications,
                        )
                        return@Column
                    }
                    if (state.busy && !state.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.error?.let {
                        Text(
                            it,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    when (state.screen) {
                        Screen.Connect -> ConnectScreen(
                            state, posting.wordPressComConfigured, openWordPressComSignIn,
                            { posting.cancelWordPressCom() }, posting::connect, posting::clearConnectError, posting::openDemo,
                        )
                        Screen.WordPressComSites -> WordPressComSitesScreen(state, posting, openNotifications)
                        Screen.Reconnect -> ReconnectScreen(state.isWordPressCom) {
                            posting.reconnect()
                            if (state.isWordPressCom) openWordPressComSignIn()
                        }
                        Screen.Posts -> PostsScreen(state, posting, openNotifications, clockPreference)
                        Screen.Stats -> StatsScreen(posting.statsSource, posting::back, posting::reconnectFromStats)
                        Screen.Preview -> PostPreview(checkNotNull(state.current), posting::back, posting::edit, clockPreference)
                        Screen.Edit -> key(state.current?.id ?: state.demoCreationToken) {
                            BlockEditorScreen(state.current, state.busy, posting::back, posting::save)
                        }
                        Screen.Media -> MediaLibraryScreen(posting.mediaLibrary, posting::back)
                    }
                }
            }
        }
        state.conflict?.let {
            ResolvePostConflict(it, state.busy, state.error, posting::cancelConflict, posting::resolveConflict)
        }
    }
    BackHandler(
        inNotifications || when (state.screen) {
            Screen.Posts -> state.isDemo || state.isWordPressCom || state.search != null
            Screen.Preview, Screen.Stats -> true
            Screen.Edit -> false
            else -> state.busy
        },
    ) {
        if (inNotifications) backFromNotifications() else posting.back()
    }
}

@Composable
private fun AppHeader(state: PostingState) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(38.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text("W", color = Color.White, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge)
        }
        FlowRow(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    "WordPress",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (state.siteLabel.isNotEmpty()) {
                    Text(state.siteLabel, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (state.isDemo) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                    Text("Demo", Modifier.padding(horizontal = 12.dp, vertical = 5.dp), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun ConnectScreen(
    state: PostingState,
    wordPressComConfigured: Boolean,
    signIn: () -> Unit,
    cancelSignIn: () -> Unit,
    connect: (String, String, String) -> Unit,
    clearError: () -> Unit,
    openDemo: () -> Unit,
) {
    val busy = state.busy || state.waitingForWordPressCom
    var site by rememberSaveable { mutableStateOf("") }
    val updateSite = { value: String ->
        site = value
        clearError()
    }
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Connect your site", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Button(signIn, Modifier.fillMaxWidth(), enabled = wordPressComConfigured && !state.busy) {
            Text("Sign in to WordPress.com")
        }
        if (!wordPressComConfigured) {
            Text("WordPress.com sign-in isn't configured in this build.", style = MaterialTheme.typography.bodySmall)
        } else if (state.waitingForWordPressCom) {
            Text("Finish signing in in your browser, or cancel to use another option.")
            TextButton(cancelSignIn) { Text("Cancel sign-in") }
        }
        HorizontalDivider(Modifier.padding(vertical = 5.dp))
        Text("Manage posts on a self-hosted WordPress site that uses HTTPS.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            site, updateSite, Modifier.fillMaxWidth(),
            label = { Text("Site address") },
            placeholder = { Text("https://example.com") },
            trailingIcon = if (site.isNotEmpty()) {
                {
                    IconButton(onClick = { updateSite("") }, enabled = !busy) {
                        Icon(painterResource(R.drawable.ic_clear), stringResource(R.string.clear_site_address))
                    }
                }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            singleLine = true,
            enabled = !busy,
        )
        OutlinedTextField(
            username, { username = it }, Modifier.fillMaxWidth(), label = { Text("Username") },
            singleLine = true, enabled = !busy,
        )
        OutlinedTextField(
            password, { password = it }, Modifier.fillMaxWidth(),
            label = { Text("Application password") },
            supportingText = { Text("Create one in your WordPress dashboard under Users → Profile.") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true,
            enabled = !busy,
        )
        Button(
            onClick = { connect(site, username, password) },
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy && site.isNotBlank() && username.isNotBlank() && password.isNotBlank(),
        ) { Text("Connect") }
        HorizontalDivider(Modifier.padding(vertical = 5.dp))
        FilledTonalButton(openDemo, Modifier.fillMaxWidth(), enabled = !busy) { Text("Try demo") }
        Text("No account needed. Demo posts are stored on this device.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ReconnectScreen(isWordPressCom: Boolean, reconnect: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Reconnect your site", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(
            if (isWordPressCom) {
                "WordPress.com no longer accepts this sign-in. Sign in to WordPress.com again to reconnect."
            } else {
                "WordPress no longer accepts your application password. Create a new one in your WordPress dashboard under Users → Profile, then reconnect."
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(reconnect, Modifier.fillMaxWidth()) { Text("Reconnect") }
    }
}

@Composable
internal fun WordPressComSitesScreen(state: PostingState, posting: PostingViewModel, openNotifications: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        item {
            Spacer(Modifier.height(24.dp))
            Text("Your WordPress.com sites", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Row {
                TextButton(posting::refreshWordPressComSites, enabled = !state.busy) { Text("Refresh sites") }
                TextButton(posting::disconnect, enabled = !state.busy) { Text("Sign out") }
            }
            TextButton(openNotifications, enabled = !state.busy) {
                Text(stringResource(R.string.notifications_title))
            }
            if (!state.busy && state.error == null && state.wordPressComSites.isEmpty()) {
                Text("No sites were found for this account.")
            }
        }
        items(state.wordPressComSites, key = WordPressComSite::id) { site ->
            HorizontalDivider()
            Column(
                Modifier.fillMaxWidth()
                    .clickable(enabled = !state.busy) { posting.openWordPressComSite(site) }
                    .padding(vertical = 16.dp),
            ) {
                Text(site.name, style = MaterialTheme.typography.titleMedium)
                Text(site.address, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PostsScreen(
    state: PostingState,
    posting: PostingViewModel,
    openNotifications: () -> Unit,
    clockPreference: String?,
) {
    val posts = remember(state.posts) { state.posts.withScheduledPostsInOrder() }
    val search = state.search
    val showResults = search?.active == true
    PullToRefreshBox(
        isRefreshing = state.refreshing,
        onRefresh = posting::refresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
            item {
                Spacer(Modifier.height(24.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Posts", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    if (state.canCreatePost) {
                        Button(posting::create, enabled = !state.busy) { Text("New post") }
                    }
                }
                if (search == null) {
                    FlowRow(Modifier.fillMaxWidth()) {
                        TextButton({ posting.openStats() }, enabled = !state.busy) { Text(stringResource(R.string.stats_title)) }
                        TextButton({ posting.loadPosts() }, enabled = !state.busy) { Text("Refresh") }
                        TextButton(posting::startSearch) { Text("Search") }
                        TextButton(posting::openMedia, enabled = !state.busy) { Text(stringResource(R.string.media_library)) }
                        if (state.isWordPressCom) {
                            TextButton(posting::leavePosts, enabled = !state.busy) { Text("Sites") }
                        }
                        TextButton(posting::disconnect, enabled = !state.busy) {
                            Text(when {
                                state.isDemo -> "Exit demo"
                                state.isWordPressCom -> "Sign out"
                                else -> "Disconnect"
                            })
                        }
                    }
                    TextButton(openNotifications, enabled = !state.busy) {
                        Text(stringResource(R.string.notifications_title))
                    }
                } else {
                    PostSearchField(search, posting::updateSearch, posting::cancelSearch)
                }
                when {
                    showResults -> SearchStatus(checkNotNull(search), posting::refresh)
                    state.posts.isEmpty() -> Text("No posts yet. Create a post to get started.", Modifier.padding(vertical = 18.dp))
                }
            }
            items(if (showResults) checkNotNull(search).results else posts, key = Post::id) { post ->
                HorizontalDivider()
                val conflicted = post.id in state.postConflicts
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        Modifier.weight(1f).clickable(enabled = !state.busy) { posting.open(post.id) }.padding(vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(post.titleForDisplay(), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(post.statusLabel(clockPreference), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        if (post.hasOfflineChanges && !conflicted) {
                            Text("Offline changes", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (post.hasOfflineChanges) PostSyncActions(post, conflicted, state.busy) { posting.retryPost(post.id) }
                }
            }
            if (showResults) {
                if (checkNotNull(search).hasMore) {
                    item {
                        TextButton(posting::loadMoreSearchResults, enabled = !search.loading) { Text("Load more results") }
                    }
                }
            } else if (state.hasMore) {
                item { TextButton({ posting.loadPosts(more = true) }, enabled = !state.busy) { Text("Load more posts") } }
            }
        }
    }
}

@Composable
private fun PostSearchField(search: PostSearch, update: (String) -> Unit, cancel: () -> Unit) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { if (search.query.isEmpty()) focus.requestFocus() }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            search.query, update, Modifier.weight(1f).focusRequester(focus),
            placeholder = { Text("Search") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            trailingIcon = if (search.query.isNotEmpty()) {
                { TextButton({ update("") }) { Text("Clear") } }
            } else null,
        )
        TextButton(cancel) { Text("Cancel") }
    }
}

@Composable
private fun SearchStatus(search: PostSearch, retry: () -> Unit) {
    when {
        search.error != null -> Column(Modifier.padding(vertical = 12.dp)) {
            Text(search.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            TextButton(retry, enabled = !search.loading) { Text("Retry") }
        }
        search.loading && search.results.isEmpty() -> {
            Text("Searching…", Modifier.padding(vertical = 18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        search.searched && search.results.isEmpty() -> {
            Text("No posts match \u201c${search.term}\u201d.", Modifier.padding(vertical = 18.dp))
        }
    }
}

@Composable
private fun PostSyncActions(post: Post, conflicted: Boolean, busy: Boolean, retry: () -> Unit) {
    val status = if (conflicted) "The content was modified on another device"
        else "The Internet connection appears to be offline."
    var expanded by remember { mutableStateOf(false) }
    if (conflicted) {
        Box(
            Modifier.size(22.dp).background(MaterialTheme.colorScheme.error, CircleShape)
                .semantics { contentDescription = "Post conflict" },
            contentAlignment = Alignment.Center,
        ) {
            Text("!", color = MaterialTheme.colorScheme.onError, style = MaterialTheme.typography.labelMedium)
        }
    }
    Box {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier.semantics { contentDescription = "More options for ${post.titleForDisplay()}" },
            enabled = !busy,
        ) {
            Text("⋮", style = MaterialTheme.typography.titleLarge)
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            Text(status, Modifier.widthIn(max = 260.dp).padding(horizontal = 12.dp, vertical = 8.dp))
            DropdownMenuItem(text = { Text("Retry") }, onClick = {
                expanded = false
                retry()
            })
        }
    }
}

@Composable
private fun PostPreview(post: Post, back: () -> Unit, edit: () -> Unit, clockPreference: String?) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(back) { Text("Back to posts") }
            if (post.isEditable) {
                Button(edit) { Text("Edit post") }
            } else {
                Text("Read-only", style = MaterialTheme.typography.labelMedium)
            }
        }
        Text(post.statusLabel(clockPreference), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        if (post.hasOfflineChanges) {
            Text("Offline changes", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Text(post.titleForDisplay(), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        val metaParts = buildList {
            if (post.sticky) add("Sticky")
            if (post.password.isNotBlank()) add("Password protected")
            if (post.slug.isNotBlank()) add("/${post.slug}")
        }
        if (metaParts.isNotEmpty()) {
            Text(
                metaParts.joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (post.excerpt.isNotBlank()) {
            Text(
                post.excerpt.asText(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider()
        PostContent(post.preview)
    }
}

private fun String.asText(): String = HtmlCompat.fromHtml(this, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim()

internal fun Post.titleForDisplay(): String = displayTitle.asText().ifBlank { "(Untitled)" }

@Composable
private fun Post.statusLabel(clockPreference: String?): String = when (status) {
    "publish" -> "Published"
    "draft" -> "Draft"
    "pending" -> "Pending review"
    "future" -> scheduledDateLabel(clockPreference)?.let { "Scheduled · $it" } ?: "Scheduled"
    "private" -> "Private"
    else -> status
}

@Composable
private fun Post.scheduledDateLabel(clockPreference: String?): String? {
    val localAsUtc = siteDate?.toInstant(ZoneOffset.UTC)
    val date = dateGmt ?: localAsUtc ?: return null
    val offsetSeconds = localAsUtc?.let { it.epochSecond - date.epochSecond }
        ?.takeIf { it in -64_800L..64_800L } ?: 0
    val offset = ZoneOffset.ofTotalSeconds(offsetSeconds.toInt())
    val locale = LocalConfiguration.current.locales[0]
    val zone = TimeZone.getTimeZone(if (offset == ZoneOffset.UTC) "GMT" else "GMT${offset.id}")
    val value = Date.from(date)
    val skeleton = when (clockPreference) {
        "12" -> "hm"
        "24" -> "Hm"
        else -> null
    }
    val dateFormat = if (skeleton == null) {
        DateFormat.getDateTimeInstance(DateFormat.RELATIVE_MEDIUM, DateFormat.SHORT, locale)
    } else {
        DateFormat.getDateInstance(DateFormat.RELATIVE_MEDIUM, locale)
    }.apply {
        timeZone = zone
        setContext(DisplayContext.CAPITALIZATION_FOR_BEGINNING_OF_SENTENCE)
    }
    val dateLabel = dateFormat.format(value)
    if (skeleton == null) return dateLabel
    val timeLabel = DateFormat.getInstanceForSkeleton(skeleton, locale).apply { timeZone = zone }.format(value)
    return RelativeDateTimeFormatter.getInstance(locale).combineDateAndTime(dateLabel, timeLabel)
}

@Composable
private fun rememberClockPreference(): String? {
    val resolver = LocalContext.current.contentResolver
    fun currentPreference() = Settings.System.getString(resolver, Settings.System.TIME_12_24)
    val preference by produceState(currentPreference(), resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                value = currentPreference()
            }
        }
        resolver.registerContentObserver(Settings.System.getUriFor(Settings.System.TIME_12_24), false, observer)
        value = currentPreference()
        awaitDispose { resolver.unregisterContentObserver(observer) }
    }
    return preference
}
