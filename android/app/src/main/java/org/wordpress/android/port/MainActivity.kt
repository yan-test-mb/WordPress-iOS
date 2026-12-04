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
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.core.text.HtmlCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Date
import kotlinx.coroutines.launch
import org.wordpress.android.port.editor.BlockEditorScreen

private const val DEMO_SCREEN = "demoScreen"
private const val DEMO_POST_ID = "demoPostId"
private const val DEMO_CREATION_TOKEN = "demoCreationToken"
private const val DEMO_SEARCH_QUERY = "demoSearchQuery"
private const val SITE_SETTINGS_ID = "siteSettingsId"
private const val SITE_SETTINGS_TITLE = "siteSettingsTitle"
private const val SITE_SETTINGS_TAGLINE = "siteSettingsTagline"
private const val CUSTOM_POST_DRAFT = "customPostDraft"
private const val SELF_HOSTED_MEDIA_SITE = "selfHostedMediaSite"
private const val SELF_HOSTED_MEDIA_QUERY = "selfHostedMediaQuery"
private const val MEDIA_DETAIL_DRAFT = "mediaDetailDraft"
private const val NOTIFICATION_INBOX = "notificationInbox"
private const val SELF_HOSTED_GATE_SITE = "selfHostedGateSite"
private const val SELF_HOSTED_STATS_GATE = "selfHostedStatsGate"

class MainActivity : ComponentActivity() {
    private val posting by viewModels<PostingViewModel>()
    private val reader by viewModels<ReaderViewModel>()
    private val notifications by viewModels<NotificationsViewModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT))
        val mediaDetail = savedInstanceState?.getBundle(MEDIA_DETAIL_DRAFT)?.let(MediaDetailLocation::fromBundle)
        savedInstanceState?.getString(DEMO_SCREEN)?.let { name ->
            Screen.entries.firstOrNull { it.name == name }?.let { screen ->
                val postId = savedInstanceState.getLong(DEMO_POST_ID).takeIf { savedInstanceState.containsKey(DEMO_POST_ID) }
                posting.restoreDemo(
                    screen,
                    postId,
                    savedInstanceState.getString(DEMO_CREATION_TOKEN),
                    savedInstanceState.getString(DEMO_SEARCH_QUERY),
                )
            }
        }
        handleWordPressComCallback(intent)
        val settingsSite = savedInstanceState?.getString(SITE_SETTINGS_ID)
        val settingsDraft = SiteSettingsDraft(
            title = savedInstanceState?.getString(SITE_SETTINGS_TITLE),
            tagline = savedInstanceState?.getString(SITE_SETTINGS_TAGLINE),
        )
        val selfHostedPostDraft = savedInstanceState?.getStringArrayList(CUSTOM_POST_DRAFT)
            ?.takeIf { it.size in 5..7 }
            ?.let { fields ->
                val (site, username, token, type, filter) = fields
                val editorId = fields.getOrNull(6)?.toLongOrNull()
                if (token.isEmpty() && (editorId == null || editorId <= 0)) return@let null
                SelfHostedPostDraftLocation(
                    site, username, fields.getOrNull(5)?.toLongOrNull(), token.ifEmpty { null }, type.ifEmpty { null },
                    CustomPostFilter.valueOf(filter), editorId,
                )
            }
        val mediaSearch = savedInstanceState?.getString(SELF_HOSTED_MEDIA_SITE)?.let {
            it to savedInstanceState.getString(SELF_HOSTED_MEDIA_QUERY).orEmpty()
        }
        notifications.restoreInboxState(savedInstanceState?.getBundle(NOTIFICATION_INBOX))
        posting.restoreSavedConnections(
            settingsSite, settingsDraft, selfHostedPostDraft, mediaDetail, mediaSearch,
            gateSite = savedInstanceState?.getString(SELF_HOSTED_GATE_SITE),
            statsGate = savedInstanceState?.getBoolean(SELF_HOSTED_STATS_GATE) == true,
        )
        setContent {
            val refreshSiteDetails = posting.hasStaleSiteDetails
            LaunchedEffect(refreshSiteDetails) {
                if (refreshSiteDetails) {
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { posting.retryStaleSiteDetails() }
                }
            }
            val dark = when (posting.appearance) {
                AppAppearance.System -> isSystemInDarkTheme()
                AppAppearance.Light -> false
                AppAppearance.Dark -> true
            }
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            WordPressApp(posting, reader, notifications, dark, ::updateOrientation, ::openWordPressComSignIn)
        }
    }

    private fun updateOrientation(connectVisible: Boolean) {
        val orientation = if (connectVisible && resources.configuration.smallestScreenWidthDp < 600) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        if (requestedOrientation != orientation) requestedOrientation = orientation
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
            startActivity(Intent(Intent.ACTION_VIEW, url.toString().toUri()))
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
            state.search?.let { outState.putString(DEMO_SEARCH_QUERY, it.query) }
        }
        outState.putBundle(NOTIFICATION_INBOX, notifications.saveInboxState())
        val site = state.site
        if (!state.isDemo && site != null && site.wordpressComId == null &&
            (state.screen == Screen.Stats || state.screen == Screen.Posts && notifications.openInbox == NotificationInboxSource.Gate)
        ) {
            outState.putString(SELF_HOSTED_GATE_SITE, site.id)
            outState.putBoolean(SELF_HOSTED_STATS_GATE, state.screen == Screen.Stats)
        }
        if (state.screen == Screen.SiteSettings) {
            outState.putString(SITE_SETTINGS_ID, state.site?.id)
            outState.putString(SITE_SETTINGS_TITLE, state.siteSettingsDraft.title)
            outState.putString(SITE_SETTINGS_TAGLINE, state.siteSettingsDraft.tagline)
        }
        posting.selfHostedPostDraftLocation()?.let { draft ->
            outState.putStringArrayList(
                CUSTOM_POST_DRAFT,
                arrayListOf(
                    draft.siteId, draft.username, draft.token.orEmpty(), draft.typeSlug.orEmpty(), draft.filter.name,
                    draft.userId?.toString().orEmpty(), draft.queuedEditorId?.toString().orEmpty(),
                ),
            )
        }
        posting.selfHostedMediaSearch()?.let { (site, query) ->
            outState.putString(SELF_HOSTED_MEDIA_SITE, site)
            outState.putString(SELF_HOSTED_MEDIA_QUERY, query)
        }
        posting.mediaDetailLocation()?.let { outState.putBundle(MEDIA_DETAIL_DRAFT, it.toBundle()) }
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

private val WordPressDarkColors = darkColorScheme(
    primary = Color(0xFFA5CBFF),
    onPrimary = Color(0xFF123355),
)

private val WordPressTypography = Typography().run {
    copy(
        displayLarge = displayLarge.copy(textDirection = TextDirection.Content),
        displayMedium = displayMedium.copy(textDirection = TextDirection.Content),
        displaySmall = displaySmall.copy(textDirection = TextDirection.Content),
        headlineLarge = headlineLarge.copy(textDirection = TextDirection.Content),
        headlineMedium = headlineMedium.copy(textDirection = TextDirection.Content),
        headlineSmall = headlineSmall.copy(textDirection = TextDirection.Content),
        titleLarge = titleLarge.copy(textDirection = TextDirection.Content),
        titleMedium = titleMedium.copy(textDirection = TextDirection.Content),
        titleSmall = titleSmall.copy(textDirection = TextDirection.Content),
        bodyLarge = bodyLarge.copy(textDirection = TextDirection.Content),
        bodyMedium = bodyMedium.copy(textDirection = TextDirection.Content),
        bodySmall = bodySmall.copy(textDirection = TextDirection.Content),
        labelLarge = labelLarge.copy(textDirection = TextDirection.Content),
        labelMedium = labelMedium.copy(textDirection = TextDirection.Content),
        labelSmall = labelSmall.copy(textDirection = TextDirection.Content),
    )
}

@Composable
internal fun WordPressApp(
    posting: PostingViewModel,
    reader: ReaderViewModel,
    notifications: NotificationsViewModel,
    dark: Boolean = false,
    onConnectVisibilityChanged: (Boolean) -> Unit = {},
    openWordPressComSignIn: () -> Unit,
) {
    val state = posting.state
    var showReader by rememberSaveable { mutableStateOf(false) }
    var reblogPostKey by rememberSaveable { mutableStateOf<String?>(null) }
    var reblogDraft by rememberSaveable(stateSaver = readerReblogDraftSaver) { mutableStateOf<ReaderReblogDraft?>(null) }
    val savedReblogId = posting.savedReaderReblogId
    LaunchedEffect(savedReblogId) {
        if (savedReblogId != null && reblogDraft?.id == savedReblogId) reblogDraft = null
    }
    val restoringMediaSearch = posting.restoringMediaSearch
    SideEffect { onConnectVisibilityChanged(state.screen == Screen.Connect && !showReader && !restoringMediaSearch) }
    val connectionForm = if (state.screen == Screen.Connect) {
        key(state.connectionId) { rememberSaveable(saver = connectionFormSaver) { ConnectionForm() } }
    } else null
    val clockPreference = rememberClockPreference()
    val openInbox = notifications.openInbox
    var scheduledOnly by rememberSaveable(state.connectionId) { mutableStateOf(false) }
    var showPublishedActions by rememberSaveable { mutableStateOf(false) }
    val publishNotice = remember { SnackbarHostState() }
    val publishedPost = state.publishedPost.takeIf { state.screen == Screen.Posts && openInbox == null }
    LaunchedEffect(publishedPost, showPublishedActions) {
        if (publishedPost != null && !showPublishedActions) {
            val result = publishNotice.showSnackbar("Post published", actionLabel = "View", withDismissAction = true)
            if (result == SnackbarResult.ActionPerformed) showPublishedActions = true
            else posting.dismissPublishSuccess()
        } else if (publishedPost == null) {
            showPublishedActions = false
        }
    }
    val notificationDetail = rememberSaveable(
        notifications,
        saver = Saver(
            save = { notifications.state.selectedId ?: it.value },
            restore = { mutableStateOf<String?>(it) },
        ),
    ) { mutableStateOf<String?>(null) }
    val fromSites = state.screen == Screen.Sites
    val inboxSource = when {
        fromSites && state.signedInToWordPressCom -> NotificationInboxSource.WordPressCom
        state.screen != Screen.Posts -> null
        state.isDemo -> NotificationInboxSource.Demo
        state.signedInToWordPressCom && state.site?.wordpressComId != null -> NotificationInboxSource.WordPressCom
        else -> NotificationInboxSource.Gate
    }
    val inNotifications = inboxSource != null && openInbox == inboxSource
    val openNotifications = { notifications.openInbox = inboxSource }
    LaunchedEffect(state.signedInToWordPressCom) {
        if (!state.signedInToWordPressCom && reader.state.signedIn) reader.start(null)
    }
    val waitingForNotificationHost = openInbox != null && !inNotifications && state.busy
    LaunchedEffect(inNotifications, inboxSource, waitingForNotificationHost) {
        if (inNotifications && inboxSource != null) {
            notifications.enter(inboxSource, posting::readWordPressComToken, notificationDetail.value)
            notificationDetail.value = null
        } else if (!waitingForNotificationHost) {
            notifications.openInbox = null
            notificationDetail.value = null
            notifications.close()
        }
    }
    fun backFromNotifications() {
        if (notifications.state.selected != null) notifications.back() else notifications.openInbox = null
    }
    val handlesBack = when (state.screen) {
        Screen.Connect -> state.sites.isNotEmpty() || state.busy || state.waitingForWordPressCom || state.signedInToWordPressCom
        Screen.Sites -> state.site != null || state.busy
        Screen.Reconnect -> state.sites.isNotEmpty()
        Screen.Posts -> state.isDemo || state.site?.wordpressComId != null || state.search != null || state.customPostType != null
        Screen.Dashboard, Screen.Edit -> false
        else -> true
    }
    val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    BackHandler(!showReader && (handlesBack || inNotifications)) {
        if (inNotifications) backFromNotifications() else posting.back()
    }
    MaterialTheme(colorScheme = if (dark) WordPressDarkColors else WordPressColors, typography = WordPressTypography) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(
                modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                if (restoringMediaSearch) {
                    Column(
                        Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(stringResource(R.string.media_restore_search))
                    }
                    return@Box
                }
                Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().fillMaxSize()) {
                    if (showReader) {
                        val draft = reblogDraft?.takeUnless { it.id == savedReblogId }
                        if (draft != null) {
                            LaunchedEffect(draft.siteId, state.busy, state.error, state.signedInToWordPressCom) {
                                if (state.signedInToWordPressCom && !state.busy && state.error == null) {
                                    posting.prepareReaderReblogSites()
                                }
                            }
                            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                            state.error?.let {
                                Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
                                if (!posting.readerReblogSitesLoaded && state.signedInToWordPressCom) {
                                    TextButton(posting::refreshWordPressComSites, enabled = !state.busy) { Text("Try again") }
                                }
                            }
                            BlockEditorScreen(
                                post = null,
                                busy = state.busy,
                                back = {
                                    posting.closeReaderReblog()
                                    reblogDraft = null
                                },
                                save = { title, body, options ->
                                    posting.saveReaderReblog(draft, title, body, options)
                                },
                                mediaRepository = remember(draft.siteId, state.sites, state.signedInToWordPressCom) {
                                    posting.readerReblogMediaRepository(draft.siteId)
                                },
                                initialTitle = draft.title,
                                initialBody = draft.body,
                                siteTimeZone = state.sites.firstOrNull { it.id == draft.siteId }?.timeZone,
                            )
                            return@Column
                        }
                        ReaderScreen(
                            reader,
                            close = { showReader = false },
                            accessToken = if (state.signedInToWordPressCom) posting::readWordPressComToken else null,
                            onReblog = { reblogPostKey = it.key },
                        )
                        val post = reblogPostKey?.let { key ->
                            reader.state.article?.takeIf { it.key == key } ?: reader.state.posts.firstOrNull { it.key == key }
                        }
                        if (post != null && state.signedInToWordPressCom) {
                            ReaderReblogPicker(
                                post,
                                posting,
                                openDraft = {
                                    reblogDraft = it
                                    reblogPostKey = null
                                },
                                dismiss = { reblogPostKey = null },
                                manageSites = {
                                    reblogPostKey = null
                                    showReader = false
                                    posting.showSites()
                                },
                            )
                        }
                        return@Column
                    }
                    val canOpenReader = !inNotifications && !state.busy &&
                        !state.waitingForWordPressCom && (state.screen == Screen.Connect || state.screen == Screen.Posts || fromSites)
                    AppHeader(state, posting, inNotifications, onReader = if (canOpenReader) ({ showReader = true }) else null) {
                        dispatcher?.onBackPressed()
                    }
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
                    state.customPostSaveNotice?.takeIf { !state.busy && state.error == null }?.let {
                        Text(
                            stringResource(it),
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    val draftKey = if (state.screen == Screen.Edit) {
                        state.selfHostedPostDraftToken ?: state.queuedDraftEditorId?.let { state.site?.id to it }
                    } else null
                    key(draftKey ?: state.connectionId) {
                        when (state.screen) {
                            Screen.Connect -> ConnectScreen(
                                checkNotNull(connectionForm), state, posting.wordPressComConfigured, openWordPressComSignIn,
                                { posting.cancelWordPressCom() }, posting::discoverSite, posting::connect,
                                posting::clearConnectError, posting::openDemo,
                            )
                            Screen.Sites -> SitesScreen(state, posting, openNotifications)
                            Screen.Dashboard -> DashboardScreen(state, posting)
                            Screen.SiteSettings -> SiteSettingsScreen(state, posting)
                            Screen.Me -> MeScreen(state, posting)
                            Screen.AccountSettings -> AccountSettingsScreen(state, posting)
                            Screen.AppSettings -> AppSettingsScreen(posting.appearance, posting::changeAppearance)
                            Screen.Posts -> PostsScreen(
                                state, posting, openNotifications, clockPreference, scheduledOnly,
                                onTabSelected = { scheduledOnly = it },
                            )
                            Screen.Media -> MediaLibraryScreen(posting.mediaLibrary, posting::back)
                            Screen.Reconnect -> ReconnectScreen(state.reconnectWordPressCom) {
                                posting.reconnect()
                                if (state.reconnectWordPressCom) openWordPressComSignIn()
                            }
                            Screen.Stats -> StatsScreen(posting.statsSource, posting::back, posting::reconnectFromStats)
                            Screen.Preview -> PostPreview(
                                checkNotNull(state.current), posting::back, posting::edit, clockPreference,
                                state.site?.timeZone, state.customPostType?.name,
                            )
                            Screen.Edit -> key(if (state.customPostType == null) state.queuedDraftEditorId ?: state.current?.id ?: state.demoCreationToken else null) {
                                BlockEditorScreen(
                                    post = state.current,
                                    draftPostId = state.queuedDraftEditorId ?: state.current?.id,
                                    rebaseRestoredDraft = state.queuedDraftEditorId != null,
                                    siteTimeZone = state.site?.timeZone,
                                    busy = state.busy,
                                    back = posting::back,
                                    save = posting::save,
                                    organization = posting.postOrganization,
                                    customType = state.customPostType,
                                    mediaRepository = posting.currentMediaRepository(),
                                )
                            }
                        }
                    }
                }
                SnackbarHost(publishNotice, Modifier.align(Alignment.BottomCenter).padding(16.dp)) { data ->
                    Snackbar(
                        action = { TextButton(onClick = data::performAction) { Text("View") } },
                        dismissAction = { TextButton(onClick = data::dismiss) { Text("Dismiss") } },
                    ) {
                        Column {
                            Text(data.visuals.message)
                            publishedPost?.let { Text(it.titleForDisplay()) }
                        }
                    }
                }
            }
        }
        state.conflict?.let {
            ResolvePostConflict(it, state.busy, state.error, posting::cancelConflict, posting::resolveConflict)
        }
        if (publishedPost != null && showPublishedActions) {
            PublishedPostNotice(publishedPost, viewInApp = { posting.open(publishedPost.id) }) {
                posting.dismissPublishSuccess()
                showPublishedActions = false
            }
        }
    }
}

@Composable
private fun AppHeader(
    state: PostingState,
    posting: PostingViewModel,
    inNotifications: Boolean,
    onReader: (() -> Unit)?,
    onBack: () -> Unit,
) {
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(38.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("W", color = MaterialTheme.colorScheme.onPrimary, fontFamily = FontFamily.Serif, style = MaterialTheme.typography.titleLarge)
            }
            Column {
                Text(
                    "WordPress",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (state.screen != Screen.Connect && state.screen != Screen.Sites) state.site?.let {
                    Text(it.label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (state.isDemo && state.screen != Screen.Connect && state.screen != Screen.Sites) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                Text("Demo", Modifier.padding(horizontal = 12.dp, vertical = 5.dp), style = MaterialTheme.typography.labelMedium)
            }
        }
        if (onReader != null) TextButton(onReader) { Text("Reader") }
        if (inNotifications) {
            TextButton(onBack) { Text("Back") }
        } else when (state.screen) {
            Screen.Dashboard -> TextButton(posting::showMe, enabled = !state.busy) { Text("Me") }
            Screen.Sites -> {
                TextButton(posting::showMe, enabled = !state.busy) { Text("Me") }
                if (state.site != null) TextButton(onBack, enabled = !state.busy) { Text("Back") }
            }
            Screen.Connect -> if (state.waitingForWordPressCom) {
                Unit
            } else if (state.sites.isEmpty() && !state.signedInToWordPressCom) {
                TextButton(posting::showMe, enabled = !state.busy) { Text("Me") }
            } else {
                TextButton(onBack, enabled = !state.busy) { Text("Back") }
            }
            Screen.Reconnect -> if (state.sites.isNotEmpty()) {
                TextButton(onBack, enabled = !state.busy) { Text("Back") }
            }
            Screen.Posts -> if (state.customPostType == null && (state.isDemo || state.site?.wordpressComId != null)) {
                TextButton(onBack, enabled = !state.busy) { Text("Back") }
            } else {
                TextButton(posting::back, enabled = !state.busy) { Text("My Site") }
            }
            Screen.Preview, Screen.Edit, Screen.Stats -> Unit
            else -> TextButton(onBack, enabled = !state.busy) { Text("Back") }
        }
    }
    HorizontalDivider()
}

private class ConnectionForm(
    site: String = "",
    username: String = "",
    step: SelfHostedSignInStep = SelfHostedSignInStep.Prologue,
    addressError: String? = null,
    restRoot: String = "",
) {
    var site by mutableStateOf(site)
    var username by mutableStateOf(username)
    var step by mutableStateOf(step)
    var addressError by mutableStateOf(addressError)
    var restRoot by mutableStateOf(restRoot)
    var password by mutableStateOf("")
}

private val connectionFormSaver = listSaver<ConnectionForm, Any?>(
    save = { listOf(it.site, it.username, it.step.name, it.addressError, it.restRoot) },
    restore = {
        ConnectionForm(it[0] as String, it[1] as String, SelfHostedSignInStep.valueOf(it[2] as String), it[3] as String?, it[4] as String)
    },
)

@Composable
private fun ConnectScreen(
    form: ConnectionForm,
    state: PostingState,
    wordPressComConfigured: Boolean,
    openWordPressCom: () -> Unit,
    cancelWordPressCom: () -> Unit,
    discoverSite: suspend (String) -> String,
    connect: (String, String, String) -> Unit,
    clearError: () -> Unit,
    openDemo: () -> Unit,
) {
    val busy = state.busy || state.waitingForWordPressCom
    var step by form::step
    var site by form::site
    var addressError by form::addressError
    var username by form::username
    var password by form::password
    var restRoot by form::restRoot
    var checkingAddress by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val updateSite = { value: String ->
        if (site != value) username = ""
        site = value
        restRoot = ""
        addressError = null
        clearError()
    }
    val goBack = {
        clearError()
        password = ""
        step = when (step) {
            SelfHostedSignInStep.Credentials -> SelfHostedSignInStep.Address
            else -> {
                updateSite("")
                username = ""
                SelfHostedSignInStep.Prologue
            }
        }
    }
    BackHandler(step != SelfHostedSignInStep.Prologue && !busy) {
        if (!checkingAddress) goBack()
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(key(step) { rememberScrollState() }).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        when (step) {
            SelfHostedSignInStep.Prologue -> SignInPrologue(
                state, wordPressComConfigured, openWordPressCom, cancelWordPressCom, openDemo,
                openSiteAddress = {
                    clearError()
                    step = SelfHostedSignInStep.Address
                },
            )
            SelfHostedSignInStep.Address -> SiteAddressStep(
                site, addressError, checkingAddress, updateSite, goBack,
                onContinue = {
                    focus.clearFocus()
                    addressError = null
                    checkingAddress = true
                    scope.launch {
                        try {
                            restRoot = discoverSite(site)
                            step = SelfHostedSignInStep.Credentials
                        } catch (error: IllegalArgumentException) {
                            addressError = error.message
                        } catch (error: SiteSignInException) {
                            addressError = error.message
                        } finally {
                            checkingAddress = false
                        }
                    }
                },
            )
            SelfHostedSignInStep.Credentials -> SiteCredentialsStep(
                site, username, password, busy, { username = it }, { password = it }, goBack,
                connect = { connect(restRoot, username, password) },
            )
        }
    }
}

private enum class SelfHostedSignInStep { Prologue, Address, Credentials }

@Composable
private fun SignInPrologue(
    state: PostingState,
    wordPressComConfigured: Boolean,
    signIn: () -> Unit,
    cancelSignIn: () -> Unit,
    openDemo: () -> Unit,
    openSiteAddress: () -> Unit,
) {
    val busy = state.busy || state.waitingForWordPressCom
    Text(if (state.sites.isEmpty()) "Connect your site" else "Add a site", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    if (state.waitingForWordPressCom) {
        Text("Finish signing in in your browser, then return to the app.")
        TextButton(cancelSignIn) { Text("Cancel sign-in") }
    } else if (!state.signedInToWordPressCom) {
        FilledTonalButton(signIn, Modifier.fillMaxWidth(), enabled = wordPressComConfigured && !busy) {
            Text("Sign in to WordPress.com")
        }
        if (!wordPressComConfigured) Text("WordPress.com sign-in isn't configured in this build.")
        HorizontalDivider()
    }
    FilledTonalButton(openSiteAddress, Modifier.fillMaxWidth(), enabled = !busy) {
        Text(stringResource(R.string.sign_in_enter_existing_site))
    }
    if (state.sites.none { it.address == null }) {
        HorizontalDivider(Modifier.padding(vertical = 5.dp))
        FilledTonalButton(openDemo, Modifier.fillMaxWidth(), enabled = !busy) { Text("Try demo") }
        Text("No account needed. Demo posts are stored on this device.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SiteAddressStep(
    site: String,
    error: String?,
    checking: Boolean,
    updateSite: (String) -> Unit,
    cancel: () -> Unit,
    onContinue: () -> Unit,
) {
    Text(stringResource(R.string.sign_in_add_self_hosted_site), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    Text(stringResource(R.string.sign_in_enter_wordpress_address))
    OutlinedTextField(
        site, updateSite, Modifier.fillMaxWidth(),
        enabled = !checking,
        isError = error != null,
        label = { Text("Site address") },
        placeholder = { Text("example.com") },
        trailingIcon = if (site.isNotEmpty()) {
            {
                IconButton(onClick = { updateSite("") }, enabled = !checking) {
                    Icon(painterResource(R.drawable.ic_clear), stringResource(R.string.clear_site_address))
                }
            }
        } else null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        singleLine = true,
    )
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Button(onContinue, Modifier.fillMaxWidth(), enabled = site.isNotBlank() && !checking) {
        Text(stringResource(if (checking) R.string.sign_in_checking_address else R.string.sign_in_continue))
    }
    TextButton(cancel, enabled = !checking) { Text(stringResource(R.string.sign_in_cancel)) }
}

@Composable
private fun SiteCredentialsStep(
    site: String,
    username: String,
    password: String,
    busy: Boolean,
    updateUsername: (String) -> Unit,
    updatePassword: (String) -> Unit,
    back: () -> Unit,
    connect: () -> Unit,
) {
    Text(stringResource(R.string.sign_in_add_self_hosted_site), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    Text(site)
    OutlinedTextField(
        username, updateUsername, Modifier.fillMaxWidth(), label = { Text("Username") },
        singleLine = true, enabled = !busy,
    )
    OutlinedTextField(
        password, updatePassword, Modifier.fillMaxWidth(),
        label = { Text("Application password") },
        supportingText = { Text("Create one in your WordPress dashboard under Users → Profile.") },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        singleLine = true,
        enabled = !busy,
    )
    Button(
        onClick = connect,
        modifier = Modifier.fillMaxWidth(),
        enabled = !busy && username.isNotBlank() && password.isNotBlank(),
    ) { Text("Connect") }
    TextButton(back, enabled = !busy) { Text(stringResource(R.string.sign_in_edit_address)) }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PostsScreen(
    state: PostingState,
    posting: PostingViewModel,
    openNotifications: () -> Unit,
    clockPreference: String?,
    scheduledOnly: Boolean,
    onTabSelected: (Boolean) -> Unit,
) {
    val type = state.customPostType
    val posts = remember(state.posts, type, scheduledOnly) {
        if (type != null) state.posts else {
            val visiblePosts = if (scheduledOnly) state.posts.filter(Post::isScheduled) else state.posts
            visiblePosts.withScheduledPostsInOrder()
        }
    }
    val search = state.search
    val showResults = search?.active == true
    val searchTerms = remember(search?.term) {
        if (search?.active == true) search.term.split(Regex("\\s+")) else emptyList()
    }
    val locale = LocalConfiguration.current.locales[0]
    PullToRefreshBox(
        isRefreshing = state.refreshing,
        onRefresh = posting::refresh,
        modifier = Modifier.fillMaxSize(),
    ) {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
            item {
                Spacer(Modifier.height(24.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(type?.name ?: "Posts", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    if (state.canCreateInCurrentList) {
                        Button(posting::create, enabled = !state.busy) {
                            Text(if (type == null) "New post" else stringResource(R.string.custom_posts_add_new))
                        }
                    }
                }
                when {
                    type != null && search == null -> {
                        CustomPostFilters(state.customPostFilter, state.busy, posting::filterCustomPosts)
                        FlowRow(Modifier.fillMaxWidth()) {
                            TextButton(posting::refresh, enabled = !state.busy) { Text("Refresh") }
                            TextButton(posting::startSearch, enabled = !state.busy) { Text("Search") }
                            if (posting.customAuthorUserId != null) {
                                CustomPostAuthorMenu(state.customAuthorId != null, state.busy, posting::filterCustomPostAuthor)
                            }
                        }
                        if (posts.isEmpty() && !state.busy && state.error == null) {
                            Text(stringResource(R.string.custom_posts_empty), Modifier.padding(vertical = 18.dp))
                        }
                    }
                    search != null -> {
                        PostSearchField(search, posting::updateSearch, posting::cancelSearch)
                        if (showResults) {
                            SearchStatus(search, posting::refresh)
                        } else if (state.posts.isEmpty() && !state.busy && state.error == null) {
                            val message = if (type == null) emptyPostsMessage(state) else stringResource(R.string.custom_posts_empty)
                            Text(message, Modifier.padding(vertical = 18.dp))
                        }
                    }
                    else -> {
                        FlowRow(Modifier.fillMaxWidth()) {
                            TextButton(posting::refresh, enabled = !state.busy) { Text("Refresh") }
                            TextButton(posting::startSearch) { Text("Search") }
                            TextButton(posting::openMedia, enabled = !state.busy) { Text(stringResource(R.string.media_library)) }
                            TextButton(posting::openStats, enabled = !state.busy) { Text(stringResource(R.string.stats_title)) }
                            if (state.site?.wordpressComId != null) {
                                TextButton(posting::showSites, enabled = !state.busy) { Text("Switch site") }
                            }
                        }
                        TextButton(openNotifications, enabled = !state.busy) { Text(stringResource(R.string.notifications_title)) }
                        PostListTabs(scheduledOnly, onTabSelected)
                        if (posts.isEmpty() && !state.busy && state.error == null) {
                            val message = when {
                                scheduledOnly && state.hasMore -> "No scheduled posts on the loaded pages."
                                scheduledOnly -> "No scheduled posts yet."
                                else -> emptyPostsMessage(state)
                            }
                            Text(message, Modifier.padding(vertical = 18.dp))
                        }
                    }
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
                        val title = post.titleForDisplay()
                        Text(
                            remember(title, searchTerms, locale) { title.withPostSearchHighlights(searchTerms, locale) },
                            style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            post.statusLabel(clockPreference, state.site?.timeZone),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                        )
                        if (showResults) {
                            val excerpt = post.excerpt.asText()
                            if (excerpt.isNotBlank()) {
                                Text(
                                    remember(excerpt, searchTerms, locale) { excerpt.withPostSearchHighlights(searchTerms, locale) },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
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
                item {
                    TextButton({ posting.loadPosts(more = true) }, enabled = !state.busy) {
                        Text(if (type == null) "Load more posts" else stringResource(R.string.custom_posts_load_more))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PostListTabs(scheduledOnly: Boolean, onTabSelected: (Boolean) -> Unit) {
    val selectedIndex = if (scheduledOnly) 1 else 0
    val tabs: @Composable () -> Unit = {
        Tab(selected = !scheduledOnly, onClick = { onTabSelected(false) }, text = { Text("All posts") })
        Tab(selected = scheduledOnly, onClick = { onTabSelected(true) }, text = { Text("Scheduled") })
    }
    if (LocalDensity.current.fontScale >= 1.5f) {
        SecondaryScrollableTabRow(selectedTabIndex = selectedIndex, edgePadding = 0.dp, tabs = tabs)
    } else {
        SecondaryTabRow(selectedTabIndex = selectedIndex, tabs = tabs)
    }
}

private fun emptyPostsMessage(state: PostingState) =
    if (state.site?.canCreatePost == true) "No posts yet. Create a post to get started." else "No published posts yet."

@Composable
private fun PostSearchField(search: PostSearch, update: (String) -> Unit, cancel: () -> Unit) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { if (search.query.isEmpty()) focus.requestFocus() }
    val input: @Composable (Modifier) -> Unit = { modifier ->
        OutlinedTextField(
            search.query, update, modifier.focusRequester(focus),
            placeholder = { Text("Search") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            trailingIcon = if (search.query.isNotEmpty()) {
                {
                    IconButton(onClick = { update("") }) {
                        Icon(painterResource(R.drawable.ic_clear), stringResource(R.string.clear_post_search))
                    }
                }
            } else null,
        )
    }
    val container = Modifier.fillMaxWidth().padding(vertical = 8.dp)
    if (LocalDensity.current.fontScale > 1f) {
        Column(container) {
            input(Modifier.fillMaxWidth())
            TextButton(cancel, Modifier.align(Alignment.End)) { Text("Cancel") }
        }
    } else {
        Row(container, verticalAlignment = Alignment.CenterVertically) {
            input(Modifier.weight(1f))
            TextButton(cancel) { Text("Cancel") }
        }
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
private fun CustomPostAuthorMenu(mine: Boolean, busy: Boolean, select: (Boolean) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val everyone = stringResource(R.string.custom_posts_author_everyone)
    val onlyMine = stringResource(R.string.custom_posts_author_mine)
    Box {
        TextButton({ expanded = true }, enabled = !busy) {
            Text(stringResource(R.string.custom_posts_author_filter, if (mine) onlyMine else everyone))
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = { Text(everyone) }, onClick = {
                expanded = false
                select(false)
            })
            DropdownMenuItem(text = { Text(onlyMine) }, onClick = {
                expanded = false
                select(true)
            })
        }
    }
}

@Composable
private fun CustomPostFilters(selected: CustomPostFilter, busy: Boolean, select: (CustomPostFilter) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (filter in CustomPostFilter.entries) {
            FilterChip(
                selected = filter == selected,
                onClick = { select(filter) },
                label = { Text(stringResource(filter.label)) },
                enabled = !busy,
            )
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
private fun PublishedPostNotice(post: Post, viewInApp: () -> Unit, dismiss: () -> Unit) {
    val context = LocalContext.current
    val link = post.link.toUri().takeIf { it.scheme in setOf("http", "https") && !it.host.isNullOrBlank() }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Post published!") },
        text = {
            Column {
                Text(post.titleForDisplay())
                TextButton(onClick = {
                    dismiss()
                    if (link == null) {
                        viewInApp()
                    } else {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, link))
                        } catch (_: ActivityNotFoundException) {
                            viewInApp()
                        }
                    }
                }) { Text("View post") }
                TextButton(onClick = {
                    val share = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, link?.toString() ?: post.displayTitle.asText())
                    context.startActivity(Intent.createChooser(share, null))
                }) { Text("Share post") }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text("Done") } },
    )
}

@Composable
private fun PostPreview(
    post: Post,
    back: () -> Unit,
    edit: () -> Unit,
    clockPreference: String?,
    siteZone: ZoneId?,
    customTypeName: String?,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(back) {
                Text(if (customTypeName == null) "Back to posts" else stringResource(R.string.custom_posts_back_to_type, customTypeName))
            }
            if (post.isEditable) {
                Button(edit) { Text(if (customTypeName == null) "Edit post" else stringResource(R.string.custom_posts_edit_item)) }
            } else {
                Text("Read-only", style = MaterialTheme.typography.labelMedium)
            }
        }
        Text(post.statusLabel(clockPreference, siteZone), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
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
private fun Post.statusLabel(clockPreference: String?, siteZone: ZoneId?): String = when (status) {
    "publish" -> "Published"
    "draft" -> "Draft"
    "pending" -> "Pending review"
    "future" -> scheduledDateLabel(clockPreference, siteZone)?.let { "Scheduled · $it" } ?: "Scheduled"
    "private" -> "Private"
    else -> status
}

@Composable
private fun Post.scheduledDateLabel(clockPreference: String?, siteZone: ZoneId?): String? {
    val zoneId = siteZone ?: siteDateOffset ?: ZoneOffset.UTC
    val date = dateGmt ?: siteDate?.atZone(zoneId)?.toInstant() ?: return null
    val locale = LocalConfiguration.current.locales[0]
    val zone = TimeZone.getTimeZone(
        when (zoneId) {
            ZoneOffset.UTC -> "GMT"
            is ZoneOffset -> "GMT${zoneId.id}"
            else -> zoneId.id
        },
    )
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
