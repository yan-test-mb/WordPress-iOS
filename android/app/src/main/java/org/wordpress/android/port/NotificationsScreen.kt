package org.wordpress.android.port

import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@Composable
internal fun NotificationsScreen(viewModel: NotificationsViewModel, @StringRes backLabel: Int, back: () -> Unit) {
    val state = viewModel.state
    Column(Modifier.fillMaxSize()) {
        TextButton(back, Modifier.padding(horizontal = 12.dp)) {
            Text(stringResource(if (state.selected == null) backLabel else R.string.notifications_back_inbox))
        }
        if (state.busy && !state.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
        state.error?.let { error ->
            Text(
                stringResource(error), Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                color = MaterialTheme.colorScheme.error,
            )
        }
        val selected = state.selected
        if (selected != null) {
            NotificationDetail(selected, state, viewModel)
        } else {
            NotificationInbox(state, viewModel)
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun NotificationInbox(state: NotificationsState, viewModel: NotificationsViewModel) {
    Text(
        stringResource(R.string.notifications_title),
        Modifier.padding(horizontal = 24.dp).semantics { heading() },
        style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
    )
    if (!state.available) {
        Text(stringResource(R.string.notifications_sign_in), Modifier.padding(24.dp))
        return
    }
    val sections = NotificationDateSection.group(state.visibleNotes)
    val pull = rememberPullToRefreshState()
    PullToRefreshBox(state.refreshing, viewModel::pullToRefresh, Modifier.fillMaxSize(), state = pull) {
        LazyColumn(Modifier.fillMaxSize().padding(top = 96.dp * pull.distanceFraction.coerceIn(0f, 1f))) {
            item(key = "filters") { NotificationInboxControls(state, viewModel) }
            if (!state.busy && state.error == null && sections.isEmpty()) {
                item { Text(stringResource(R.string.notifications_empty), Modifier.padding(24.dp)) }
            }
            sections.forEach { (section, notes) ->
                item(key = section.name) {
                    Text(
                        stringResource(section.label),
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 24.dp, vertical = 8.dp).semantics { heading() },
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                items(notes, key = InboxNotification::id) { note ->
                    NotificationRow(
                        note, !state.busy, { viewModel.open(note) }, { viewModel.toggleRead(note.id) },
                        { viewModel.toggleApproval(note.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun NotificationInboxControls(state: NotificationsState, viewModel: NotificationsViewModel) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        NotificationFilter.entries.forEach { filter ->
            FilterChip(
                selected = state.filter == filter,
                onClick = { viewModel.filter(filter) },
                label = { Text(stringResource(filter.label)) },
            )
        }
    }
    Row(Modifier.padding(horizontal = 12.dp)) {
        TextButton(viewModel::refresh, enabled = !state.busy) { Text(stringResource(R.string.notifications_refresh)) }
        TextButton(viewModel::markAllRead, enabled = !state.busy && state.notes.any(InboxNotification::unread)) {
            Text(stringResource(R.string.notifications_mark_all_read))
        }
    }
}

private enum class NotificationSwipe { Resting, MarkRead, ShowApproval }

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun NotificationRow(
    note: InboxNotification,
    enabled: Boolean,
    open: () -> Unit,
    toggleRead: () -> Unit,
    toggleApproval: () -> Unit,
) {
    val readLabel = stringResource(if (note.unread) R.string.notifications_swipe_read else R.string.notifications_swipe_unread)
    val approved = note.comment?.approved?.takeIf { note.type == "comment" }
    val approvalLabel = approved?.let {
        stringResource(if (it) R.string.notifications_swipe_unapprove else R.string.notifications_swipe_approve)
    }
    val approvalWidth = 144.dp
    val approvalOffset = with(LocalDensity.current) { approvalWidth.toPx() }
    val readThreshold = with(LocalDensity.current) { 56.dp.toPx() }
    val swipe = remember { AnchoredDraggableState(NotificationSwipe.Resting) }
    val flingBehavior = AnchoredDraggableDefaults.flingBehavior(swipe, positionalThreshold = { distance ->
        if (swipe.offset > 0f) readThreshold.coerceAtMost(distance) else distance / 2
    })
    var rowWidth by remember { mutableStateOf(0) }
    var previousSwipe by remember { mutableStateOf(NotificationSwipe.Resting) }
    val scope = rememberCoroutineScope()
    val revealed = swipe.settledValue == NotificationSwipe.ShowApproval
    val applyApproval = {
        scope.launch { swipe.animateTo(NotificationSwipe.Resting) }
        toggleApproval()
    }
    LaunchedEffect(swipe.settledValue) {
        val settled = swipe.settledValue
        val closedApproval = previousSwipe == NotificationSwipe.ShowApproval
        previousSwipe = settled
        if (settled == NotificationSwipe.MarkRead) {
            if (enabled && !closedApproval) toggleRead()
            swipe.animateTo(NotificationSwipe.Resting)
        }
    }
    LaunchedEffect(rowWidth, approvalLabel != null, approvalOffset) {
        if (rowWidth > 0) {
            swipe.updateAnchors(DraggableAnchors {
                NotificationSwipe.Resting at 0f
                NotificationSwipe.MarkRead at rowWidth.toFloat()
                if (approvalLabel != null) NotificationSwipe.ShowApproval at -approvalOffset.coerceAtMost(rowWidth.toFloat())
            })
        }
    }
    Box(
        Modifier.fillMaxWidth().clipToBounds().onSizeChanged { rowWidth = it.width }
            .anchoredDraggable(swipe, Orientation.Horizontal, enabled = enabled, flingBehavior = flingBehavior),
    ) {
        if (!revealed && swipe.offset > 0f) {
            Box(
                Modifier.matchParentSize().background(MaterialTheme.colorScheme.onSurfaceVariant)
                    .padding(start = 24.dp).clearAndSetSemantics {},
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(readLabel, color = MaterialTheme.colorScheme.surface)
            }
        }
        if (approvalLabel != null && swipe.offset < 0f) {
            val colors = MaterialTheme.colorScheme
            Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
                Box(
                    Modifier.width(approvalWidth).fillMaxHeight()
                        .background(if (approved == true) colors.onSurfaceVariant else colors.primary)
                        .then(
                            if (revealed) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = applyApproval)
                            else Modifier.clearAndSetSemantics {},
                        ).padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(approvalLabel, color = if (approved == true) colors.surface else colors.onPrimary, textAlign = TextAlign.Center)
                }
            }
        }
        Surface(Modifier.offset {
            val offset = swipe.offset.takeIf(Float::isFinite) ?: 0f
            IntOffset((if (revealed) offset.coerceAtMost(0f) else offset).roundToInt(), 0)
        }) {
            Column {
                HorizontalDivider(Modifier.padding(horizontal = 24.dp))
                Column(
                    Modifier.fillMaxWidth().clickable(enabled = enabled) {
                        if (revealed) scope.launch { swipe.animateTo(NotificationSwipe.Resting) } else open()
                    }
                        .semantics {
                            if (enabled) customActions = buildList {
                                add(CustomAccessibilityAction(readLabel) {
                                    toggleRead()
                                    true
                                })
                                if (approvalLabel != null && !revealed) add(CustomAccessibilityAction(approvalLabel) {
                                    applyApproval()
                                    true
                                })
                            }
                        }.padding(horizontal = 24.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (note.unread) {
                        Text(
                            stringResource(R.string.notifications_filter_unread), color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    Text(
                        note.displaySubject(), style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (note.unread) FontWeight.Bold else FontWeight.Normal,
                    )
                    note.preview?.let {
                        Text(
                            it, style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NotificationDetail(note: InboxNotification, state: NotificationsState, viewModel: NotificationsViewModel) {
    var draft by rememberSaveable(note.id) { mutableStateOf("") }
    LaunchedEffect(state.replySent) {
        if (state.replySent) draft = ""
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            note.title ?: stringResource(note.detailTitle),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
        )
        Text(note.displaySubject(), style = MaterialTheme.typography.titleMedium)
        note.body.ifEmpty { listOfNotNull(note.preview) }.filterNot { it == note.subject }.forEach { text ->
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
        TextButton(onClick = { viewModel.setRead(note.unread) }, enabled = !state.busy) {
            Text(stringResource(if (note.unread) R.string.notifications_mark_read else R.string.notifications_mark_unread))
        }
        note.comment?.let { comment ->
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                comment.liked?.let { liked ->
                    TextButton(viewModel::toggleLike, enabled = !state.busy) {
                        Text(stringResource(if (liked) R.string.notifications_unlike else R.string.notifications_like))
                    }
                }
            }
            if (comment.canReply) {
                OutlinedTextField(
                    draft,
                    {
                        if (it != draft) viewModel.clearReplyConfirmation()
                        draft = it
                    },
                    Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.notifications_reply_label)) },
                    enabled = !state.busy, minLines = 2,
                )
                Button(onClick = { viewModel.reply(draft) }, enabled = !state.busy && draft.isNotBlank()) {
                    Text(stringResource(R.string.notifications_reply))
                }
                if (state.replySent) Text(stringResource(R.string.notifications_reply_sent))
            }
            CommentStatusControls(comment, !state.busy, viewModel)
        }
    }
}

private val NotificationDateSection.label: Int
    get() = when (this) {
        NotificationDateSection.Today -> R.string.notifications_today
        NotificationDateSection.Yesterday -> R.string.notifications_yesterday
        NotificationDateSection.Days -> R.string.notifications_older_days
        NotificationDateSection.Weeks -> R.string.notifications_older_week
        NotificationDateSection.Months -> R.string.notifications_older_month
    }

@Composable
private fun CommentStatusControls(comment: NotificationComment, enabled: Boolean, viewModel: NotificationsViewModel) {
    if (comment.approved == null && !comment.canSpam && !comment.canTrash) return
    Text(
        stringResource(R.string.notifications_comment_status),
        Modifier.semantics { heading() },
        style = MaterialTheme.typography.labelMedium,
    )
    comment.approved?.let { approved ->
        CommentStatusRow(R.string.notifications_approved, approved && comment.moderation == null, enabled) {
            viewModel.setApproval(true)
        }
        CommentStatusRow(R.string.notifications_pending, !approved && comment.moderation == null, enabled) {
            viewModel.setApproval(false)
        }
    }
    if (comment.canSpam) {
        CommentStatusRow(R.string.notifications_spam, comment.moderation == CommentModeration.Spam, enabled) {
            viewModel.moderate(CommentModeration.Spam)
        }
    }
    if (comment.moderation == CommentModeration.Trash) {
        Text(stringResource(R.string.notifications_trashed_status), style = MaterialTheme.typography.bodyMedium)
    } else if (comment.canTrash && comment.moderation == null) {
        TextButton(
            onClick = { viewModel.moderate(CommentModeration.Trash) },
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
        ) {
            Text(stringResource(R.string.notifications_trash), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun CommentStatusRow(@StringRes label: Int, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label))
        RadioButton(selected, onClick = null, enabled = enabled)
    }
    HorizontalDivider()
}

@Composable
private fun InboxNotification.displaySubject(): String = subject.ifBlank { stringResource(R.string.notifications_generic_detail) }

private val InboxNotification.detailTitle: Int
    get() = when (type) {
        "comment" -> R.string.notifications_comment_detail
        "like", "comment_like" -> R.string.notifications_filter_likes
        "follow" -> R.string.notifications_filter_follows
        else -> R.string.notifications_generic_detail
    }

private val NotificationFilter.label: Int
    get() = when (this) {
        NotificationFilter.All -> R.string.notifications_filter_all
        NotificationFilter.Unread -> R.string.notifications_filter_unread
        NotificationFilter.Comments -> R.string.notifications_filter_comments
        NotificationFilter.Follows -> R.string.notifications_filter_follows
        NotificationFilter.Likes -> R.string.notifications_filter_likes
    }
