package org.wordpress.android.port.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import org.wordpress.android.port.CustomPostType
import org.wordpress.android.port.MediaRepository
import org.wordpress.android.port.R
import org.wordpress.android.port.displayCount
import org.wordpress.android.port.postSettingsDraftSaver
import org.wordpress.android.port.PostChoiceKind
import org.wordpress.android.port.supports
import org.wordpress.android.port.withDisplayLocale

private val tomorrowShortcutTime = LocalTime.of(9, 0)
private val shortcutTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

@Composable
internal fun PostSettingsDialog(
    initial: PostSettingsDraft,
    zone: ZoneId,
    choices: PostChoiceCatalog,
    savedSettings: PostSettingsDraft,
    customType: CustomPostType?,
    mediaRepository: MediaRepository? = null,
    onApply: (PostSettingsDraft) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by rememberSaveable(initial, stateSaver = postSettingsDraftSaver) { mutableStateOf(initial) }
    var pickingDate by rememberSaveable(initial) { mutableStateOf(false) }
    var picker by rememberSaveable { mutableStateOf<PostChoiceKind?>(null) }
    var confirmDiscard by rememberSaveable(initial) { mutableStateOf(false) }
    var stickyOverride by rememberSaveable(initial) { mutableStateOf<Boolean?>(null) }
    val unpinForNewPassword = savedSettings.sticky && savedSettings.password.isBlank() &&
        initial.password.isBlank() && draft.password.isNotBlank()
    val sticky = stickyOverride ?: (draft.sticky && !unpinForNewPassword)
    val validationError = draft.validate()
    val hasChanges = draft.copy(sticky = sticky) != initial
    val requestDismiss = {
        if (hasChanges) confirmDiscard = true else onDismiss()
    }

    AlertDialog(
        onDismissRequest = requestDismiss,
        properties = DialogProperties(dismissOnClickOutside = !hasChanges),
        title = { Text("Post settings", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Status", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PostStatusOption.entries.forEach { option ->
                        FilterChip(
                            selected = draft.status == option.apiValue,
                            onClick = {
                                val nextPassword = if (option == PostStatusOption.PRIVATE) "" else draft.password
                                val nextDate = if (option == PostStatusOption.FUTURE && draft.scheduledDateGmt.isBlank()) {
                                    PostSettingsDraft.formatUtc(Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MINUTES))
                                } else {
                                    draft.scheduledDateGmt
                                }
                                draft = draft.copy(
                                    status = option.apiValue,
                                    password = nextPassword,
                                    scheduledDateGmt = nextDate,
                                )
                            },
                            label = { Text(option.label) },
                        )
                    }
                }

                HorizontalDivider()

                if (customType.supports("thumbnail")) {
                    FeaturedImageSection(
                        featuredMediaId = draft.featuredMediaId,
                        mediaRepository = mediaRepository,
                        onFeaturedMediaChange = { draft = draft.copy(featuredMediaId = it) },
                    )
                    HorizontalDivider()
                }

                Text("Publish date", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                OutlinedButton(onClick = { pickingDate = true }) {
                    Text("Choose date and time")
                }
                draft.parsedScheduledInstant()?.let { Text(scheduleDateLabel(it, zone)) }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = {
                        val nextStatus = if (draft.status == "future") "draft" else draft.status
                        draft = draft.copy(scheduledDateGmt = "", status = nextStatus)
                    }) {
                        Text("Immediately")
                    }
                    OutlinedButton(onClick = {
                        val oneHour = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MINUTES)
                        draft = draft.copy(
                            scheduledDateGmt = PostSettingsDraft.formatUtc(oneHour),
                            status = "future",
                        )
                    }) {
                        Text("+${displayCount(1)} hour")
                    }
                    OutlinedButton(onClick = {
                        val tomorrow = Instant.now()
                            .atZone(zone)
                            .plusDays(1)
                            .with(tomorrowShortcutTime)
                            .toInstant()
                        draft = draft.copy(
                            scheduledDateGmt = PostSettingsDraft.formatUtc(tomorrow),
                            status = "future",
                        )
                    }) {
                        val time = shortcutTimeFormatter.withDisplayLocale(LocalConfiguration.current.locales[0])
                            .format(tomorrowShortcutTime)
                        Text("Tomorrow $time")
                    }
                }

                HorizontalDivider()

                if (choices.available) {
                    LaunchedEffect(choices) { choices.loadAuthorPermission() }
                    Text("Organization", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    PostChoiceKind.entries.filter { it != PostChoiceKind.Author || choices.canAssignAuthor }.forEach { kind ->
                        val selected = draft.selected(kind)
                        LaunchedEffect(kind, selected) { if (selected.isNotEmpty()) choices.load(kind) }
                        OutlinedButton(onClick = { picker = kind }, modifier = Modifier.fillMaxWidth()) {
                            Text("${kind.label}: ${choices.summary(kind, selected, if (kind == PostChoiceKind.Author) "Default" else "None")}")
                        }
                    }
                }

                if (customType.supports("excerpt")) {
                    OutlinedTextField(
                        value = draft.excerpt,
                        onValueChange = { draft = draft.copy(excerpt = it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Excerpt") },
                        minLines = 2,
                    )
                }

                OutlinedTextField(
                    value = draft.slug,
                    onValueChange = { draft = draft.copy(slug = it) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("URL slug") },
                    placeholder = { Text("auto-generated-from-title") },
                    singleLine = true,
                )

                if (draft.status != "private") {
                    OutlinedTextField(
                        value = draft.password,
                        onValueChange = { draft = draft.copy(password = it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Post password (optional)") },
                        singleLine = true,
                    )
                }

                if (customType.supports("post-formats")) {
                    Text("Post format", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        PostFormatOption.entries.forEach { option ->
                            FilterChip(
                                selected = draft.format == option.apiValue,
                                onClick = { draft = draft.copy(format = option.apiValue) },
                                label = { Text(option.label) },
                            )
                        }
                    }
                }

                if (customType.supports("comments")) {
                    HorizontalDivider()
                    if (customType == null) {
                        SettingToggleRow(
                            title = "Stick to the top of the blog",
                            checked = sticky,
                            onCheckedChange = { stickyOverride = it },
                        )
                    }
                    SettingToggleRow(
                        title = "Allow comments",
                        checked = draft.allowComments,
                        onCheckedChange = { draft = draft.copy(allowComments = it) },
                    )
                    SettingToggleRow(
                        title = "Allow pingbacks & trackbacks",
                        checked = draft.allowPings,
                        onCheckedChange = { draft = draft.copy(allowPings = it) },
                    )
                }

                if (validationError != null) {
                    Text(
                        validationError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onApply(draft.copy(sticky = sticky))
                },
                enabled = validationError == null,
            ) {
                Text("Done")
            }
        },
        dismissButton = {
            TextButton(onClick = requestDismiss) {
                Text("Cancel")
            }
        },
    )
    if (pickingDate) {
        PostSchedulePicker(
            draft.parsedScheduledInstant(),
            zone,
            onDismiss = { pickingDate = false },
            futureOnly = draft.status == "future",
            onSelect = {
                val status = if (it.isAfter(Instant.now())) "future"
                    else draft.status
                draft = draft.copy(scheduledDateGmt = PostSettingsDraft.formatUtc(it), status = status)
                pickingDate = false
            },
        )
    }
    picker?.takeIf { it != PostChoiceKind.Author || choices.canAssignAuthor }?.let { kind ->
        PostOrganizationPicker(
            kind, draft.selected(kind), choices,
            onSelect = { selected ->
                draft = when (kind) {
                    PostChoiceKind.Categories -> draft.copy(categoryIds = selected)
                    PostChoiceKind.Tags -> draft.copy(tagIds = selected)
                    PostChoiceKind.Author -> draft.copy(authorId = selected.single())
                }
            },
            dismiss = { picker = null },
        )
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            text = { Text("You have unsaved changes. Are you sure you want to discard them?") },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text("Discard Changes", color = MaterialTheme.colorScheme.error) }
            },
        )
    }
}

@Composable
internal fun PrepublishingDialog(
    settings: PostSettingsDraft,
    zone: ZoneId,
    onScheduleDate: (Instant) -> Unit,
    choices: PostChoiceCatalog,
    customType: CustomPostType?,
    mediaRepository: MediaRepository? = null,
    onFeaturedMediaChange: (Long) -> Unit = {},
    onEditSettings: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    var pickingDate by rememberSaveable { mutableStateOf(false) }
    val validationError = settings.validate()
    val heading = when (settings.status) {
        "future" -> "Schedule this post?"
        "pending" -> "Submit for review?"
        "private" -> "Publish privately?"
        else -> if (customType == null) {
            "Publish this post?"
        } else {
            val name = customType.singularName?.replaceFirstChar { it.lowercase(Locale.getDefault()) }
                ?: stringResource(R.string.custom_posts_item)
            stringResource(R.string.custom_posts_publish_confirmation, name)
        }
    }
    val confirmText = when (settings.status) {
        "future" -> "Schedule"
        "pending" -> "Submit"
        "private" -> "Publish privately"
        else -> "Publish"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(heading, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SummaryRow("Status", PostStatusOption.fromApi(settings.status).label)
                SummaryRow("Visibility", settings.visibilityLabel())
                val publishDate = settings.parsedScheduledInstant()?.let { scheduleDateLabel(it, zone) }
                if (settings.status in setOf("publish", "future")) {
                    TextButton(onClick = { pickingDate = true }) {
                        Text("Publish date: ${publishDate ?: "Immediately"}")
                    }
                } else {
                    SummaryRow("Publish date", publishDate ?: "Immediately")
                }
                if (choices.available) {
                    listOf(PostChoiceKind.Categories, PostChoiceKind.Tags).forEach { kind ->
                        val selected = settings.selected(kind)
                        LaunchedEffect(kind, selected) { if (selected.isNotEmpty()) choices.load(kind) }
                        SummaryRow(kind.label, choices.summary(kind, selected))
                    }
                }
                if (settings.slug.isNotBlank()) {
                    SummaryRow("Slug", settings.slug)
                }
                if (settings.excerpt.isNotBlank()) {
                    SummaryRow("Excerpt", settings.excerpt)
                }
                if (settings.sticky) {
                    SummaryRow("Sticky", "Pinned to top")
                }
                if (customType.supports("thumbnail")) {
                    HorizontalDivider()
                    FeaturedImageSection(
                        featuredMediaId = settings.featuredMediaId,
                        mediaRepository = mediaRepository,
                        onFeaturedMediaChange = onFeaturedMediaChange,
                    )
                }
                if (validationError != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        validationError,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
                    TextButton(
                        onClick = onEditSettings,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Edit post settings")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = validationError == null,
            ) {
                Text(confirmText)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
    if (pickingDate) {
        PostSchedulePicker(
            settings.parsedScheduledInstant(),
            zone,
            onDismiss = { pickingDate = false },
            onSelect = {
                onScheduleDate(it)
                pickingDate = false
            },
        )
    }
}

private fun PostSettingsDraft.selected(kind: PostChoiceKind): List<Long> = when (kind) {
    PostChoiceKind.Categories -> categoryIds
    PostChoiceKind.Tags -> tagIds
    PostChoiceKind.Author -> listOfNotNull(authorId)
}

@Composable
private fun SettingToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, modifier = Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SummaryRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}
