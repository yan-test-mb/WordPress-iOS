package org.wordpress.android.port

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.text.DateFormat
import java.time.Instant
import java.util.Date

@Composable
internal fun ResolvePostConflict(
    conflict: PostConflict,
    busy: Boolean,
    error: String?,
    cancel: () -> Unit,
    resolve: (Boolean) -> Unit,
) {
    var keepLocal by rememberSaveable(conflict.local.id) { mutableStateOf<Boolean?>(null) }
    Dialog(
        onDismissRequest = cancel,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column {
                Text(
                    "Resolve Conflict",
                    modifier = Modifier.padding(start = 24.dp, top = 12.dp, end = 24.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(cancel, enabled = !busy) { Text("Cancel") }
                    TextButton(
                        { keepLocal?.let(resolve) },
                        enabled = keepLocal != null && !busy,
                    ) { Text("Save") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                HorizontalDivider()
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "\"${conflict.local.titleForDisplay()}\"",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text("The post was modified on another device. Please select the version of the post to keep.")
                    Column(Modifier.selectableGroup()) {
                        ConflictVersion("Current device", conflict.local.modifiedGmt, keepLocal == true, !busy) {
                            keepLocal = true
                        }
                        HorizontalDivider()
                        ConflictVersion("Another device", conflict.remote.modifiedGmt, keepLocal == false, !busy) {
                            keepLocal = false
                        }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}

@Composable
private fun ConflictVersion(
    title: String,
    modified: Instant?,
    selected: Boolean,
    enabled: Boolean,
    select: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, enabled, Role.RadioButton, select).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            modified?.let {
                Text(
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date.from(it)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        RadioButton(selected, onClick = null, enabled = enabled)
    }
}
