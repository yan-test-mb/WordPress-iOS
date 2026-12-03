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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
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
    val shortWindow = LocalConfiguration.current.screenHeightDp < 360
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column {
                Column(Modifier.padding(horizontal = 16.dp, vertical = if (shortWindow) 4.dp else 16.dp)) {
                    if (shortWindow) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PreviewTitle(title, Modifier.weight(1f), maxLines = 1)
                            PreviewDeviceMenu(device) { device = it }
                            TextButton(onClick = onClose) { Text("Dismiss") }
                        }
                    } else {
                        PreviewTitle(title)
                    }
                    Text(
                        summary,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = if (shortWindow) 1 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!shortWindow) PreviewDevicePicker(device) { device = it }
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
                            MaterialTheme(typography = previewTypography(scale)) {
                                PostContent(
                                    html.ifBlank { "<p>This post has no content.</p>" },
                                    Modifier.widthIn(max = ContentWidth).padding(16.dp),
                                )
                            }
                        }
                    }
                }
                if (!shortWindow) {
                    HorizontalDivider()
                    TextButton(onClick = onClose, modifier = Modifier.padding(8.dp).align(Alignment.End)) {
                        Text("Dismiss")
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewTitle(title: String, modifier: Modifier = Modifier, maxLines: Int = 2) {
    Text(
        title.ifBlank { "(Untitled)" },
        modifier = modifier,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun PreviewDeviceMenu(device: PreviewDevice, selectDevice: (PreviewDevice) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text(device.label) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            PreviewDevice.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    leadingIcon = { RadioButton(device == option, onClick = null) },
                    onClick = {
                        expanded = false
                        selectDevice(option)
                    },
                    modifier = Modifier.semantics {
                        role = Role.RadioButton
                        selected = device == option
                    },
                )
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

@Composable
private fun previewTypography(scale: Float): Typography {
    val density = LocalDensity.current
    val type = MaterialTheme.typography
    val compensation = 1f + (1f / scale - 1f) * (density.fontScale - 1f).coerceIn(0f, 1f)
    if (compensation == 1f) return type

    fun TextUnit.compensated() = with(density) { (toDp() * compensation).toSp() }
    fun TextStyle.compensated() = copy(fontSize = fontSize.compensated(), lineHeight = lineHeight.compensated())
    return type.copy(
        headlineSmall = type.headlineSmall.compensated(),
        titleLarge = type.titleLarge.compensated(),
        titleMedium = type.titleMedium.compensated(),
        titleSmall = type.titleSmall.compensated(),
        bodyLarge = type.bodyLarge.compensated(),
        bodyMedium = type.bodyMedium.compensated(),
        bodySmall = type.bodySmall.compensated(),
    )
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
