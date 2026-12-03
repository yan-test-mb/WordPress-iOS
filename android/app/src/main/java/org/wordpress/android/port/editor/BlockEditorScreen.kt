package org.wordpress.android.port.editor

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.autoSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.alpha
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.wordpress.android.port.CustomPostType
import org.wordpress.android.port.MediaItem
import org.wordpress.android.port.MediaRepository
import org.wordpress.android.port.Post
import org.wordpress.android.port.PostEditDraft
import org.wordpress.android.port.PostOrganization
import org.wordpress.android.port.PostSaveOptions
import org.wordpress.android.port.R
import org.wordpress.android.port.SelfHostedDraftOwner
import org.wordpress.android.port.displayCount
import org.wordpress.android.port.mediaUpload
import org.wordpress.android.port.postEditDraftSaver
import org.wordpress.android.port.supports

@Composable
internal fun BlockEditorScreen(
    post: Post?,
    siteTimeZone: ZoneId? = null,
    busy: Boolean,
    back: () -> Unit,
    save: (String, String, PostSaveOptions) -> Unit,
    organization: PostOrganization? = null,
    customType: CustomPostType? = null,
    mediaRepository: MediaRepository? = null,
    initialTitle: String = post?.title.orEmpty(),
    initialBody: String = post?.body.orEmpty(),
    draftPostId: Long? = post?.id,
    draftOwner: SelfHostedDraftOwner? = null,
    rebaseRestoredDraft: Boolean = false,
) {
    val scheduleZone = siteTimeZone ?: post?.siteDateOffset ?: ZoneId.systemDefault()
    val customTypeName = customType?.name
    val hasTitle = customType.supports("title")
    val initialSettings = remember(post) { PostSettingsDraft.fromPost(post) }
    val choices = remember(organization) { PostChoiceCatalog(organization) }

    val baseline = PostEditDraft(title = initialTitle, body = initialBody, settings = initialSettings)
    val saver = postEditDraftSaver(draftPostId, baseline.takeIf { rebaseRestoredDraft }, draftOwner)
    var draft by rememberSaveable(stateSaver = saver) {
        mutableStateOf(baseline)
    }

    var imageSitePickerImageIndex by rememberSaveable(stateSaver = editorStateSaver<Int?>(draft.bodyRebasedOnRestore, null)) {
        mutableStateOf<Int?>(null)
    }
    var blocks by remember {
        val parsed = GutenbergCodec.parse(draft.body)
        mutableStateOf(parsed.ifEmpty { listOf(GutenbergCodec.createEmpty(BlockType.PARAGRAPH)) })
    }
    var imageSitePickerBlockId by remember {
        mutableStateOf(imageSitePickerImageIndex?.let { blocks.filterIsInstance<EditorBlock.Image>().getOrNull(it)?.id })
    }
    var selectedBlockId by remember { mutableStateOf<String?>(blocks.firstOrNull()?.id) }
    var history by remember { mutableStateOf(EditorHistory<List<EditorBlock>>()) }

    var showMoreMenu by remember { mutableStateOf(false) }
    var showInserter by remember { mutableStateOf(false) }
    var showSettings by rememberSaveable(stateSaver = editorStateSaver(draft.visibilityResetOnRestore, false)) {
        mutableStateOf(false)
    }
    val settingsGeneration = rememberSaveable(saver = Saver<Int, Int>(
        save = { it },
        restore = { if (draft.visibilityResetOnRestore) it + 1 else it },
    )) { 0 }
    var showPreview by rememberSaveable { mutableStateOf(false) }
    var transformBlockId by remember { mutableStateOf<String?>(null) }
    var linkTargetBlockId by remember { mutableStateOf<String?>(null) }
    var deviceUploadBlockId by rememberSaveable(stateSaver = editorStateSaver<String?>(draft.bodyRebasedOnRestore, null)) {
        mutableStateOf<String?>(null)
    }
    var uploadingBlockId by remember { mutableStateOf<String?>(null) }
    var uploadingUri by remember { mutableStateOf<Uri?>(null) }
    var uploadJob by remember { mutableStateOf<Job?>(null) }
    var savedFailedUploads by rememberSaveable(stateSaver = editorStateSaver(draft.bodyRebasedOnRestore, emptyList<String>())) {
        mutableStateOf<List<String>>(emptyList())
    }
    var failedUploads by remember {
        val images = blocks.filterIsInstance<EditorBlock.Image>()
        mutableStateOf(
            savedFailedUploads.mapNotNull { entry ->
                val (index, uri, message) = entry.split('\u0000', limit = 3).takeIf { it.size == 3 } ?: return@mapNotNull null
                images.getOrNull(index.toInt())?.let { it.id to FailedImageUpload(Uri.parse(uri), message) }
            }.toMap(),
        )
    }
    LaunchedEffect(failedUploads, blocks) {
        savedFailedUploads = failedUploads.mapNotNull { (blockId, failure) ->
            reparsedImageIndex(blocks, blockId)?.let { "$it\u0000${failure.uri}\u0000${failure.message}" }
        }
    }
    val uploadingBlockImage = uploadingBlockId != null
    val publishOverrideSaver = editorStateSaver<String?>(draft.visibilityResetOnRestore, null)
    var publishOverrideStatus by rememberSaveable(stateSaver = publishOverrideSaver) { mutableStateOf<String?>(null) }
    var publishOverrideDate by rememberSaveable(stateSaver = publishOverrideSaver) { mutableStateOf<String?>(null) }

    var lastSavedPost by remember { mutableStateOf(post) }
    LaunchedEffect(post) {
        if (post != lastSavedPost) {
            lastSavedPost = post
            if (draft.body != initialBody) {
                blocks = GutenbergCodec.parse(initialBody).ifEmpty { listOf(GutenbergCodec.createEmpty(BlockType.PARAGRAPH)) }
                selectedBlockId = blocks.firstOrNull()?.id
            }
            draft = draft.copy(title = initialTitle, body = initialBody, settings = initialSettings)
        }
    }

    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()

    val syncBlocks = { nextBlocks: List<EditorBlock>, recordUndo: Boolean ->
        if (recordUndo) {
            history = history.record(blocks)
        } else if (history.canRedo) {
            history = history.clearRedo()
        }
        blocks = nextBlocks
        val serialized = serializeEditorBlocks(nextBlocks)
        draft = draft.copy(body = serialized)
    }

    val applyPickedImageToBlock: (String, MediaItem) -> Unit = { targetId, item ->
        val idx = blocks.indexOfFirst { it.id == targetId }
        if (idx >= 0) {
            val current = blocks[idx] as? EditorBlock.Image
            if (current != null) {
                failedUploads = failedUploads - targetId
                val updated = current.copy(
                    mediaId = item.id,
                    url = item.sourceUrl ?: item.thumbnail.orEmpty(),
                    alt = item.metadata.altText,
                    caption = item.metadata.caption,
                    originalRaw = null,
                )
                val next = blocks.toMutableList().apply { set(idx, updated) }
                syncBlocks(next, true)
            }
        }
    }

    val startBlockUpload: (String, Uri) -> Unit = start@{ targetId, uri ->
        val repo = mediaRepository ?: return@start
        if (uploadingBlockId != null) return@start
        uploadingBlockId = targetId
        uploadingUri = uri
        failedUploads = failedUploads - targetId
        uploadJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val uploaded = runInterruptible(Dispatchers.IO) { repo.upload(resolver.mediaUpload(uri)) }
                ensureActive()
                applyPickedImageToBlock(targetId, uploaded)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                failedUploads = failedUploads + (targetId to FailedImageUpload(uri, mediaErrorMessage(failure)))
            } finally {
                if (uploadJob === coroutineContext[Job]) {
                    uploadJob = null
                    uploadingBlockId = null
                    uploadingUri = null
                }
            }
        }
        uploadJob?.start()
    }

    val deviceImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val targetId = deviceUploadBlockId
        deviceUploadBlockId = null
        if (uri == null || targetId == null) return@rememberLauncherForActivityResult
        startBlockUpload(targetId, uri)
    }

    val currentBody = draft.body
    val hasChanges = draft.title != initialTitle ||
        currentBody != initialBody ||
        draft.settings != initialSettings

    val leave = {
        if (!busy) {
            if (hasChanges) {
                draft = draft.copy(confirmDiscard = true)
            } else {
                back()
            }
        }
    }

    fun buildSaveOptions(targetStatus: String?, settings: PostSettingsDraft = draft.settings): PostSaveOptions {
        val effectiveStatus = targetStatus ?: settings.status
        val scheduledInstant = settings.parsedScheduledInstant()
        return PostSaveOptions(
            status = effectiveStatus,
            dateGmt = scheduledInstant,
            clearDateGmt = scheduledInstant == null && effectiveStatus == "publish" && post?.dateGmt != null,
            excerpt = settings.excerpt,
            slug = settings.slug,
            sticky = settings.sticky,
            format = settings.format,
            commentStatus = if (settings.allowComments) "open" else "closed",
            pingStatus = if (settings.allowPings) "open" else "closed",
            password = if (effectiveStatus == "private") "" else settings.password,
            categoryIds = settings.categoryIds.takeUnless { it.toSet() == post?.categoryIds.orEmpty().toSet() },
            tagIds = settings.tagIds.takeUnless { it.toSet() == post?.tagIds.orEmpty().toSet() },
            authorId = settings.authorId.takeUnless { it == post?.authorId },
            explicitlySticksWithPassword = settings.sticky && settings.password.isNotBlank() &&
                initialSettings.sticky && initialSettings.password.isBlank() && effectiveStatus != "private",
            featuredMediaId = settings.featuredMediaId,
        )
    }

    val triggerSave = { targetStatus: String? ->
        val effectiveStatus = targetStatus ?: draft.settings.status
        val effectiveSettings = draft.settings.copy(status = effectiveStatus)
        val validationError = effectiveSettings.validate()
        if (validationError != null) {
            showSettings = true
        } else if (effectiveSettings.needsPrepublishingConfirmation(post?.status)) {
            publishOverrideStatus = effectiveStatus
            publishOverrideDate = null
            draft = draft.copy(confirmPublish = true)
        } else {
            save(draft.title, currentBody, buildSaveOptions(effectiveStatus))
        }
    }

    val allowQuickPublish = post == null || post.status == "draft"
    val isUpdatingPublished = post?.status == "publish" && draft.settings.status == "publish"
    val canSave = !busy && (!isUpdatingPublished || hasChanges) && (
        draft.title.isNotBlank() || currentBody.isNotBlank() ||
            customType != null && customType.supports("excerpt") && draft.settings.excerpt.isNotBlank()
        )
    val stats = remember(blocks, draft.codeMode, draft.body) {
        val targetBlocks = if (draft.codeMode) GutenbergCodec.parse(draft.body) else blocks
        GutenbergCodec.stats(targetBlocks)
    }

    BackHandler(onBack = leave)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = leave, enabled = !busy) { Text("Cancel") }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (!draft.codeMode) {
                    TextButton(
                        onClick = {
                            history.undo(blocks)?.let { (restored, nextHistory) ->
                                history = nextHistory
                                blocks = restored
                                draft = draft.copy(body = serializeEditorBlocks(restored))
                            }
                        },
                        enabled = !busy && history.canUndo,
                    ) { Text("Undo") }
                    TextButton(
                        onClick = {
                            history.redo(blocks)?.let { (restored, nextHistory) ->
                                history = nextHistory
                                blocks = restored
                                draft = draft.copy(body = serializeEditorBlocks(restored))
                            }
                        },
                        enabled = !busy && history.canRedo,
                    ) { Text("Redo") }
                }
                Box {
                    TextButton(onClick = { showMoreMenu = true }, enabled = !busy) { Text("More") }
                    DropdownMenu(
                        expanded = showMoreMenu,
                        onDismissRequest = { showMoreMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (draft.codeMode) "Visual Editor" else "Code Editor") },
                            onClick = {
                                showMoreMenu = false
                                if (draft.codeMode) {
                                    val parsed = GutenbergCodec.parse(draft.body)
                                    blocks = parsed.ifEmpty { listOf(GutenbergCodec.createEmpty(BlockType.PARAGRAPH)) }
                                    selectedBlockId = blocks.firstOrNull()?.id
                                    history = history.clear()
                                    draft = draft.copy(codeMode = false)
                                } else {
                                    draft = draft.copy(codeMode = true)
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Post Settings") },
                            onClick = {
                                showMoreMenu = false
                                showSettings = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Preview") },
                            onClick = {
                                showMoreMenu = false
                                showPreview = true
                            },
                        )
                        if (post == null || post.status == "draft" || post.status == "pending") {
                            DropdownMenuItem(
                                text = { Text("Save Draft") },
                                enabled = canSave,
                                onClick = {
                                    showMoreMenu = false
                                    save(draft.title, currentBody, buildSaveOptions("draft"))
                                },
                            )
                        }
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = {
                                Text(
                                    "Blocks: ${displayCount(stats.blockCount)}, Words: ${displayCount(stats.wordCount)}, " +
                                        "Characters: ${displayCount(stats.characterCount)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            },
                            enabled = false,
                            onClick = {},
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                when {
                    customTypeName != null && post == null -> stringResource(R.string.custom_posts_new_editor, customTypeName)
                    customTypeName != null -> stringResource(R.string.custom_posts_edit_editor, customTypeName)
                    post == null -> "New post"
                    else -> "Edit post"
                },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.clickable(enabled = !busy) { showSettings = true },
            ) {
                Text(
                    "${PostStatusOption.fromApi(draft.settings.status).label} · ${draft.settings.visibilityLabel()}",
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }

        if (hasTitle) {
            OutlinedTextField(
                value = draft.title,
                onValueChange = { draft = draft.copy(title = it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Title") },
                singleLine = true,
                enabled = !busy,
            )
        }

        if (draft.codeMode) {
            Text(
                "Code Editor — raw Gutenberg block HTML",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = draft.body,
                onValueChange = { draft = draft.copy(body = it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Content") },
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                minLines = 10,
                enabled = !busy,
            )
        } else {
            blocks.forEachIndexed { index, block ->
                val isSelected = selectedBlockId == block.id
                BlockCard(
                    block = block,
                    index = index,
                    totalCount = blocks.size,
                    selected = isSelected,
                    busy = busy || uploadingBlockImage,
                    canPickMedia = mediaRepository != null,
                    uploading = uploadingBlockId == block.id,
                    uploadError = failedUploads[block.id]?.message,
                    pendingImageUri = (if (uploadingBlockId == block.id) uploadingUri else failedUploads[block.id]?.uri)?.toString(),
                    onRetryUpload = { failedUploads[block.id]?.let { startBlockUpload(block.id, it.uri) } },
                    onStopUpload = {
                        if (uploadingBlockId == block.id) {
                            uploadJob?.cancel()
                            uploadJob = null
                            uploadingBlockId = null
                            uploadingUri = null
                        }
                        failedUploads = failedUploads - block.id
                    },
                    onSelect = { selectedBlockId = block.id },
                    onUpdate = { updated ->
                        val next = blocks.toMutableList().apply { set(index, updated) }
                        syncBlocks(next, false)
                    },
                    onPickSiteImage = {
                        imageSitePickerImageIndex = reparsedImageIndex(blocks, block.id)
                        imageSitePickerBlockId = block.id
                    },
                    onPickDeviceImage = {
                        deviceUploadBlockId = block.id
                        deviceImagePicker.launch(arrayOf("image/*"))
                    },
                    onMoveUp = {
                        if (index > 0) {
                            val next = blocks.toMutableList()
                            val moved = next.removeAt(index)
                            next.add(index - 1, moved)
                            syncBlocks(next, true)
                        }
                    },
                    onMoveDown = {
                        if (index < blocks.lastIndex) {
                            val next = blocks.toMutableList()
                            val moved = next.removeAt(index)
                            next.add(index + 1, moved)
                            syncBlocks(next, true)
                        }
                    },
                    onDuplicate = {
                        val copy = GutenbergCodec.duplicate(block)
                        val next = blocks.toMutableList().apply { add(index + 1, copy) }
                        selectedBlockId = copy.id
                        syncBlocks(next, true)
                    },
                    onTransformRequest = { transformBlockId = block.id },
                    onInlineFormat = { tag ->
                        if (tag == "a") {
                            linkTargetBlockId = block.id
                        } else {
                            val formatted = applyInlineFormatToBlock(block, tag, null)
                            if (formatted != block) {
                                val next = blocks.toMutableList().apply { set(index, formatted) }
                                syncBlocks(next, true)
                            }
                        }
                    },
                    onDelete = {
                        val next = blocks.filterNot { it.id == block.id }
                            .ifEmpty { listOf(GutenbergCodec.createEmpty(BlockType.PARAGRAPH)) }
                        selectedBlockId = next.getOrNull(index.coerceAtMost(next.lastIndex))?.id
                        syncBlocks(next, true)
                    },
                )
            }

            OutlinedButton(
                onClick = { showInserter = true },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
            ) {
                Text("+ Add block")
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (allowQuickPublish && draft.settings.status == "draft") {
                Button(
                    onClick = { save(draft.title, currentBody, buildSaveOptions("draft")) },
                    modifier = Modifier.weight(1f),
                    enabled = canSave,
                ) {
                    Text("Save draft")
                }
                FilledTonalButton(
                    onClick = { triggerSave("publish") },
                    modifier = Modifier.weight(1f),
                    enabled = canSave,
                ) {
                    Text("Publish…")
                }
            } else {
                Button(
                    onClick = { triggerSave(null) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = canSave,
                ) {
                    Text(draft.settings.primaryActionLabel(post?.status))
                }
            }
        }
    }

    if (showInserter) {
        BlockInserterDialog(
            onSelect = { type ->
                showInserter = false
                val created = GutenbergCodec.createEmpty(type)
                val selectedIdx = blocks.indexOfFirst { it.id == selectedBlockId }
                val insertAt = if (selectedIdx >= 0) selectedIdx + 1 else blocks.size
                val next = blocks.toMutableList().apply { add(insertAt, created) }
                selectedBlockId = created.id
                syncBlocks(next, true)
            },
            onDismiss = { showInserter = false },
        )
    }

    if (showSettings) {
        key(settingsGeneration) {
            PostSettingsDialog(
                zone = scheduleZone,
                initial = publishOverrideDate?.let {
                    draft.settings.copy(status = "future", scheduledDateGmt = it)
                } ?: draft.settings,
                choices = choices,
                savedSettings = initialSettings,
                customType = customType,
                mediaRepository = mediaRepository,
                onApply = { updated ->
                    draft = draft.copy(settings = updated)
                    publishOverrideDate = null
                    showSettings = false
                },
                onDismiss = {
                    publishOverrideDate = null
                    showSettings = false
                },
            )
        }
    }

    if (showPreview) {
        EditorPreview(
            title = draft.title,
            summary = "${PostStatusOption.fromApi(draft.settings.status).label} · " +
                "${displayCount(stats.blockCount)} blocks · ${displayCount(stats.wordCount)} words",
            html = currentBody,
            onClose = { showPreview = false },
        )
    }

    imageSitePickerBlockId?.let { targetId ->
        val repo = mediaRepository
        val closePicker = {
            imageSitePickerImageIndex = null
            imageSitePickerBlockId = null
        }
        if (repo != null && blocks.any { it.id == targetId && it is EditorBlock.Image }) {
            SiteMediaPickerDialog(
                mediaRepository = repo,
                title = "Choose image from Site Media",
                onSelect = { item ->
                    applyPickedImageToBlock(targetId, item)
                    closePicker()
                },
                onDismiss = closePicker,
            )
        } else {
            closePicker()
        }
    }

    transformBlockId?.let { targetId ->
        val block = blocks.firstOrNull { it.id == targetId }
        if (block != null) {
            AlertDialog(
                onDismissRequest = { transformBlockId = null },
                title = { Text("Transform block") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf(
                            BlockType.PARAGRAPH,
                            BlockType.HEADING,
                            BlockType.LIST,
                            BlockType.QUOTE,
                            BlockType.CODE,
                        ).forEach { target ->
                            TextButton(
                                onClick = {
                                    val idx = blocks.indexOfFirst { it.id == targetId }
                                    if (idx >= 0) {
                                        val transformed = GutenbergCodec.transform(block, target)
                                        if (transformed != block) {
                                            val next = blocks.toMutableList().apply {
                                                set(idx, transformed)
                                            }
                                            syncBlocks(next, true)
                                        }
                                    }
                                    transformBlockId = null
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(target.label)
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { transformBlockId = null }) { Text("Cancel") } },
            )
        }
    }

    linkTargetBlockId?.let { targetId ->
        var href by remember { mutableStateOf("https://") }
        AlertDialog(
            onDismissRequest = { linkTargetBlockId = null },
            title = { Text("Wrap text with link") },
            text = {
                OutlinedTextField(
                    value = href,
                    onValueChange = { href = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("URL") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val idx = blocks.indexOfFirst { it.id == targetId }
                        if (idx >= 0 && href.isNotBlank()) {
                            val updated = applyInlineFormatToBlock(blocks[idx], "a", href)
                            val next = blocks.toMutableList().apply { set(idx, updated) }
                            syncBlocks(next, true)
                        }
                        linkTargetBlockId = null
                    },
                    enabled = href.isNotBlank(),
                ) { Text("Apply") }
            },
            dismissButton = { TextButton(onClick = { linkTargetBlockId = null }) { Text("Cancel") } },
        )
    }

    if (draft.confirmDiscard) {
        AlertDialog(
            onDismissRequest = { draft = draft.copy(confirmDiscard = false) },
            title = { Text("Discard unsaved changes?") },
            confirmButton = {
                TextButton({
                    draft = draft.copy(confirmDiscard = false)
                    back()
                }) { Text("Discard") }
            },
            dismissButton = {
                TextButton({ draft = draft.copy(confirmDiscard = false) }) { Text("Keep editing") }
            },
        )
    }

    if (draft.confirmPublish) {
        val statusToConfirm = publishOverrideStatus ?: draft.settings.status
        val confirmSettings = draft.settings.copy(
            status = statusToConfirm,
            scheduledDateGmt = publishOverrideDate ?: draft.settings.scheduledDateGmt,
        )
        PrepublishingDialog(
            zone = scheduleZone,
            settings = confirmSettings,
            onScheduleDate = {
                publishOverrideStatus = "future"
                publishOverrideDate = PostSettingsDraft.formatUtc(it)
            },
            choices = choices,
            customType = customType,
            mediaRepository = mediaRepository,
            onFeaturedMediaChange = { mediaId ->
                draft = draft.copy(settings = draft.settings.copy(featuredMediaId = mediaId))
            },
            onEditSettings = {
                draft = draft.copy(confirmPublish = false)
                publishOverrideStatus = null
                showSettings = true
            },
            onConfirm = {
                draft = draft.copy(confirmPublish = false)
                publishOverrideStatus = null
                publishOverrideDate = null
                save(draft.title, currentBody, buildSaveOptions(statusToConfirm, confirmSettings))
            },
            onDismiss = {
                publishOverrideStatus = null
                publishOverrideDate = null
                draft = draft.copy(confirmPublish = false)
            },
        )
    }
}

private data class FailedImageUpload(val uri: Uri, val message: String)

private fun <T> editorStateSaver(discardOnRestore: Boolean, initial: T): Saver<T, Any> =
    if (discardOnRestore) Saver(save = { it }, restore = { initial }) else autoSaver()

private fun reparsedImageIndex(blocks: List<EditorBlock>, blockId: String): Int? {
    var targetStart = -1
    val serialized = GutenbergCodec.serialize(blocks) { candidate, start ->
        if (candidate.id == blockId) targetStart = start
    }
    var imageIndex = 0
    var found: Int? = null
    GutenbergCodec.parse(serialized) { candidate, start ->
        if (candidate is EditorBlock.Image) {
            if (start == targetStart) found = imageIndex
            imageIndex++
        }
    }
    return found
}

@Composable
private fun BlockCard(
    block: EditorBlock,
    index: Int,
    totalCount: Int,
    selected: Boolean,
    busy: Boolean,
    canPickMedia: Boolean,
    uploading: Boolean,
    uploadError: String?,
    pendingImageUri: String?,
    onRetryUpload: () -> Unit,
    onStopUpload: () -> Unit,
    onSelect: () -> Unit,
    onUpdate: (EditorBlock) -> Unit,
    onPickSiteImage: () -> Unit,
    onPickDeviceImage: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDuplicate: () -> Unit,
    onTransformRequest: () -> Unit,
    onInlineFormat: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val borderColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !busy, onClick = onSelect),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(if (selected) 2.dp else 1.dp, borderColor),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    blockBadge(block),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                )
                if (selected) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TextButton(onClick = onMoveUp, enabled = !busy && index > 0) { Text("Up") }
                        TextButton(onClick = onMoveDown, enabled = !busy && index < totalCount - 1) { Text("Down") }
                        TextButton(onClick = onDuplicate, enabled = !busy) { Text("Copy") }
                        if (block !is EditorBlock.Separator && block !is EditorBlock.Image && block !is EditorBlock.Unsupported) {
                            TextButton(onClick = onTransformRequest, enabled = !busy) { Text("Type") }
                        }
                        TextButton(onClick = onDelete, enabled = !busy) { Text("Delete") }
                    }
                }
            }

            if (selected && (block is EditorBlock.Paragraph || block is EditorBlock.Heading || block is EditorBlock.Quote)) {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    InlineFormatButton("B", stringResource(R.string.editor_format_bold), !busy, { onInlineFormat("strong") }, fontWeight = FontWeight.Bold)
                    InlineFormatButton("I", stringResource(R.string.editor_format_italic), !busy, { onInlineFormat("em") }, fontStyle = FontStyle.Italic)
                    InlineFormatButton("S", stringResource(R.string.editor_format_strikethrough), !busy, { onInlineFormat("s") })
                    InlineFormatButton("</>", stringResource(R.string.editor_format_code), !busy, { onInlineFormat("code") })
                    OutlinedButton(onClick = { onInlineFormat("a") }, enabled = !busy) { Text("Link") }
                }
            }

            when (block) {
                is EditorBlock.Paragraph -> {
                    OutlinedTextField(
                        value = block.text,
                        onValueChange = { if (it != block.text) onUpdate(block.copy(text = it, originalRaw = null)) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(if (index == 0) "Content" else "Paragraph") },
                        placeholder = { Text("Start writing…") },
                        minLines = 2,
                        enabled = !busy,
                    )
                }
                is EditorBlock.Heading -> {
                    if (selected) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            (1..6).forEach { level ->
                                FilterChip(
                                    selected = block.level == level,
                                    onClick = { if (level != block.level) onUpdate(block.copy(level = level, originalRaw = null)) },
                                    label = { Text("H$level") },
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = block.text,
                        onValueChange = { if (it != block.text) onUpdate(block.copy(text = it, originalRaw = null)) },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Heading") },
                        textStyle = when (block.level) {
                            1 -> MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
                            2 -> MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                            else -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        },
                        enabled = !busy,
                    )
                }
                is EditorBlock.ListBlock -> {
                    if (selected) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !block.ordered,
                                onClick = { if (block.ordered) onUpdate(block.copy(ordered = false, originalRaw = null)) },
                                label = { Text("Bulleted") },
                            )
                            FilterChip(
                                selected = block.ordered,
                                onClick = { if (!block.ordered) onUpdate(block.copy(ordered = true, originalRaw = null)) },
                                label = { Text("Numbered") },
                            )
                        }
                    }
                    val joinedItems = block.items.joinToString("\n")
                    OutlinedTextField(
                        value = joinedItems,
                        onValueChange = { value ->
                            if (value != joinedItems) {
                                onUpdate(block.copy(items = value.split("\n"), originalRaw = null))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(if (block.ordered) "Numbered items (one per line)" else "List items (one per line)") },
                        minLines = 2,
                        enabled = !busy,
                    )
                }
                is EditorBlock.Quote -> {
                    Row(Modifier.fillMaxWidth()) {
                        Box(
                            Modifier
                                .width(4.dp)
                                .height(96.dp)
                                .background(MaterialTheme.colorScheme.primary),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = block.text,
                                onValueChange = { if (it != block.text) onUpdate(block.copy(text = it, originalRaw = null)) },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Quote") },
                                minLines = 2,
                                enabled = !busy,
                            )
                            OutlinedTextField(
                                value = block.citation,
                                onValueChange = { if (it != block.citation) onUpdate(block.copy(citation = it, originalRaw = null)) },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Citation (optional)") },
                                singleLine = true,
                                enabled = !busy,
                            )
                        }
                    }
                }
                is EditorBlock.Code -> {
                    OutlinedTextField(
                        value = block.code,
                        onValueChange = { if (it != block.code) onUpdate(block.copy(code = it, originalRaw = null)) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Code") },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        minLines = 3,
                        enabled = !busy,
                    )
                }
                is EditorBlock.Separator -> {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 8.dp),
                        thickness = 2.dp,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
                is EditorBlock.Image -> {
                    if (canPickMedia) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            OutlinedButton(onClick = onPickSiteImage, enabled = !busy) {
                                Text("Site Media")
                            }
                            OutlinedButton(onClick = onPickDeviceImage, enabled = !busy) {
                                Text("From device")
                            }
                        }
                    }
                    if (pendingImageUri != null) {
                        EditorImagePreview(
                            url = pendingImageUri,
                            alt = if (uploading) "Image being uploaded" else "Image that failed to upload",
                            modifier = Modifier.alpha(0.4f),
                        )
                    }
                    if (uploading) {
                        Text("Uploading image…", style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        OutlinedButton(onClick = onStopUpload) {
                            Text("Stop upload")
                        }
                    }
                    if (uploadError != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    "Image upload failed",
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    uploadError,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = onRetryUpload, enabled = !busy) {
                                        Text("Retry upload")
                                    }
                                    OutlinedButton(onClick = onStopUpload, enabled = !busy) {
                                        Text("Stop upload")
                                    }
                                }
                            }
                        }
                    }
                    if (block.url.isNotBlank()) {
                        EditorImagePreview(url = block.url, alt = block.alt)
                    }
                    OutlinedTextField(
                        value = block.url,
                        onValueChange = { if (it != block.url) onUpdate(block.copy(url = it, originalRaw = null)) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Image URL") },
                        placeholder = { Text("https://example.com/photo.jpg") },
                        singleLine = true,
                        enabled = !busy,
                    )
                    OutlinedTextField(
                        value = block.alt,
                        onValueChange = { if (it != block.alt) onUpdate(block.copy(alt = it, originalRaw = null)) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Alt text") },
                        singleLine = true,
                        enabled = !busy,
                    )
                    OutlinedTextField(
                        value = block.caption,
                        onValueChange = { if (it != block.caption) onUpdate(block.copy(caption = it, originalRaw = null)) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Caption (optional)") },
                        singleLine = true,
                        enabled = !busy,
                    )
                }
                is EditorBlock.Unsupported -> {
                    var editingRaw by remember(block.id) { mutableStateOf(false) }
                    Text(
                        "Preserved block (${block.blockName}). Untouched content round-trips verbatim.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (editingRaw) {
                        OutlinedTextField(
                            value = block.rawHtml,
                            onValueChange = { onUpdate(block.copy(rawHtml = it)) },
                            modifier = Modifier.fillMaxWidth(),
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            minLines = 3,
                            enabled = !busy,
                        )
                    }
                    if (selected) {
                        TextButton(onClick = { editingRaw = !editingRaw }, enabled = !busy) {
                            Text(if (editingRaw) "Hide raw HTML" else "Edit raw HTML")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BlockInserterDialog(
    onSelect: (BlockType) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add block", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BlockType.entries.forEach { type ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(type) },
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(type.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                type.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun serializeEditorBlocks(blocks: List<EditorBlock>): String {
    if (blocks.size == 1) {
        val only = blocks.single()
        if (only is EditorBlock.Paragraph && only.originalRaw == null && only.text.isEmpty()) {
            return ""
        }
    }
    return GutenbergCodec.serialize(blocks)
}

private fun blockBadge(block: EditorBlock): String = when (block) {
    is EditorBlock.Paragraph -> "Paragraph"
    is EditorBlock.Heading -> "Heading · H${block.level}"
    is EditorBlock.ListBlock -> if (block.ordered) "Numbered list" else "Bulleted list"
    is EditorBlock.Quote -> "Quote"
    is EditorBlock.Code -> "Code"
    is EditorBlock.Separator -> "Separator"
    is EditorBlock.Image -> if (block.mediaId != null) "Image #${block.mediaId}" else "Image"
    is EditorBlock.Unsupported -> block.blockName
}

@Composable
private fun InlineFormatButton(
    glyph: String,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    fontWeight: FontWeight? = null,
    fontStyle: FontStyle? = null,
) {
    OutlinedButton(onClick, Modifier.semantics { contentDescription = label }, enabled = enabled) {
        Text(glyph, Modifier.clearAndSetSemantics {}, fontWeight = fontWeight, fontStyle = fontStyle)
    }
}

private fun applyInlineFormatToBlock(block: EditorBlock, tag: String, href: String?): EditorBlock = when (block) {
    is EditorBlock.Paragraph -> block.copy(
        text = GutenbergCodec.applyInlineFormat(block.text, tag, href),
        originalRaw = null,
    )
    is EditorBlock.Heading -> block.copy(
        text = GutenbergCodec.applyInlineFormat(block.text, tag, href),
        originalRaw = null,
    )
    is EditorBlock.Quote -> block.copy(
        text = GutenbergCodec.applyInlineFormat(block.text, tag, href),
        originalRaw = null,
    )
    else -> block
}
