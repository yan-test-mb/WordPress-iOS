package org.wordpress.android.port.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.wordpress.android.port.PostContent
import kotlin.math.roundToInt

enum class PreviewDevice(val label: String, val width: Dp) {
    Mobile("Mobile", 400.dp),
    Tablet("Tablet", 800.dp),
    Desktop("Desktop", 1200.dp),
}

// The content column width of WordPress block themes such as Twenty Twenty-Five.
private val ContentWidth = 645.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorPreview(title: String, summary: String, html: String, onClose: () -> Unit) {
    var device by rememberSaveable { mutableStateOf(PreviewDevice.Mobile) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        title.ifBlank { "(Untitled)" },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(summary, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    PreviewDevicePicker(device) { device = it }
                }
                HorizontalDivider()
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    // Like iOS, Mobile is the phone's own width (up to 400dp) and is never scaled.
                    val viewport = if (device == PreviewDevice.Mobile) minOf(device.width, maxWidth) else device.width
                    val scale = (maxWidth / viewport).coerceAtMost(1f)
                    Box(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .testTag("editorPreview")
                            .semantics { contentDescription = "${device.label} preview" },
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Box(Modifier.scaledToFit(viewport, scale), contentAlignment = Alignment.TopCenter) {
                            PostContent(
                                html.ifBlank { "<p>This post has no content.</p>" },
                                Modifier.widthIn(max = ContentWidth).padding(16.dp),
                            )
                        }
                    }
                }
                HorizontalDivider()
                TextButton(onClick = onClose, modifier = Modifier.padding(8.dp).align(Alignment.End)) {
                    Text("Dismiss")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PreviewDevicePicker(device: PreviewDevice, selectDevice: (PreviewDevice) -> Unit) {
    val labelStyle = MaterialTheme.typography.labelLarge
    val textMeasurer = rememberTextMeasurer()
    val labels = PreviewDevice.entries
    val minimumSegmentWidth = with(LocalDensity.current) {
        labels.maxOf { textMeasurer.measure(it.label, style = labelStyle, maxLines = 1).size.width.toDp() } + 56.dp
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        if (maxWidth >= minimumSegmentWidth * labels.size) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                labels.forEach { option ->
                    SegmentedButton(
                        selected = device == option,
                        onClick = { selectDevice(option) },
                        shape = SegmentedButtonDefaults.itemShape(option.ordinal, labels.size),
                    ) { Text(option.label) }
                }
            }
        } else {
            Column(Modifier.selectableGroup()) {
                labels.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                            selected = device == option,
                            onClick = { selectDevice(option) },
                            role = Role.RadioButton,
                        ).padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(device == option, onClick = null)
                        Text(option.label, style = labelStyle)
                    }
                }
            }
        }
    }
}

private fun Modifier.scaledToFit(viewport: Dp, scale: Float): Modifier = layout { measurable, constraints ->
    val width = viewport.roundToPx()
    val placeable = measurable.measure(Constraints(minWidth = width, maxWidth = width))
    val height = (placeable.height * scale).roundToInt()
    layout((width * scale).roundToInt(), height) {
        placeable.placeWithLayer(0, 0) {
            scaleX = scale
            scaleY = scale
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
        }
    }
}
