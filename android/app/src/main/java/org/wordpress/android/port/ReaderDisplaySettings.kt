package org.wordpress.android.port

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal enum class ReaderFont(val label: String, val css: String) {
    Sans("Sans serif", "sans-serif"),
    Serif("Serif", "serif"),
    Mono("Monospace", "monospace"),
}

internal enum class ReaderPalette(
    val label: String,
    val background: String,
    val foreground: String,
    val link: String,
) {
    System("System", "#ffffff", "#162332", "#145da0"),
    Soft("Soft", "#f2f2f2", "#2d2e2e", "#145da0"),
    Sepia("Sepia", "#eae0cd", "#27201b", "#145da0"),
    Evening("Evening", "#3a3a3c", "#d0d0d7", "#99caff"),
    Oled("OLED", "#000000", "#f7f9fc", "#99caff"),
    Hacker("h4x0r", "#000000", "#00ff00", "#99caff"),
    Candy("Candy", "#ffe8fd", "#004ec4", "#004ec4"),
}

internal val readerTextSizes = listOf(80, 90, 100, 120, 140, 160, 180)

@Composable
internal fun ReaderDisplaySettingsDialog(
    palette: ReaderPalette,
    onPalette: (ReaderPalette) -> Unit,
    font: ReaderFont,
    onFont: (ReaderFont) -> Unit,
    zoom: Int,
    smaller: (() -> Unit)?,
    larger: (() -> Unit)?,
    dismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Display settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Color theme", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ReaderPalette.entries.forEach { choice ->
                        FilterChip(palette == choice, { onPalette(choice) }, { Text(choice.label) })
                    }
                }
                Text("Font", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ReaderFont.entries.forEach { choice ->
                        FilterChip(font == choice, { onFont(choice) }, { Text(choice.label) })
                    }
                }
                Text("Text size", style = MaterialTheme.typography.titleSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ smaller?.invoke() }, enabled = smaller != null) { Text("Smaller") }
                    Text(displayPercent(zoom / 100.0))
                    TextButton({ larger?.invoke() }, enabled = larger != null) { Text("Larger") }
                }
            }
        },
        confirmButton = { TextButton(dismiss) { Text("Done") } },
    )
}
