package org.wordpress.android.port.editor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerLayoutType
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Date
import java.util.TimeZone

@Composable
internal fun scheduleDateLabel(instant: Instant, zone: ZoneId): String {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val timeZone = TimeZone.getTimeZone(if (zone is ZoneOffset) "GMT${zone.id.takeUnless { it == "Z" }.orEmpty()}" else zone.id)
    val date = Date.from(instant)
    val day = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, locale)
        .apply { this.timeZone = timeZone }.format(date)
    val time = android.text.format.DateFormat.getTimeFormat(context)
        .apply { this.timeZone = timeZone }.format(date)
    return android.icu.text.RelativeDateTimeFormatter.getInstance(locale).combineDateAndTime(day, time)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PostSchedulePicker(
    initial: Instant?,
    zone: ZoneId,
    onDismiss: () -> Unit,
    futureOnly: Boolean = false,
    onSelect: (Instant) -> Unit,
) {
    val context = LocalContext.current
    val seed = rememberSaveable(initial) { (initial ?: Instant.now().plusSeconds(3600)).toEpochMilli() }
    val now = Instant.now()
    val earliest = now.plusSeconds(60)
    val start = Instant.ofEpochMilli(seed)
        .let { if (futureOnly && !it.isAfter(earliest)) earliest.plusSeconds(60) else it }
        .atZone(zone)
    var selectedDay by rememberSaveable { mutableStateOf<Long?>(null) }
    val day = selectedDay
    if (day == null) {
        val picker = rememberDatePickerState(
            initialSelectedDateMillis = start.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                    !futureOnly || !Instant.ofEpochMilli(utcTimeMillis).atOffset(ZoneOffset.UTC).toLocalDate()
                        .isBefore(earliest.atZone(zone).toLocalDate())
            },
        )
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(onClick = { selectedDay = picker.selectedDateMillis }, enabled = picker.selectedDateMillis != null) {
                    Text("Next")
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        ) { DatePicker(picker) }
    } else {
        val picker = rememberTimePickerState(
            initialHour = start.hour,
            initialMinute = start.minute,
            is24Hour = android.text.format.DateFormat.is24HourFormat(context),
        )
        val selected = scheduleInstant(day, picker.hour, picker.minute, zone)
        val canSelect = !futureOnly || isValidFutureSchedule(selected, now)
        val configuration = LocalConfiguration.current
        val compact = configuration.screenHeightDp < 480 || configuration.screenWidthDp < 360
        AlertDialog(
            onDismissRequest = onDismiss,
            modifier = if (compact) Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 16.dp) else Modifier,
            properties = DialogProperties(usePlatformDefaultWidth = !compact),
            title = { Text("Select time") },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    TimePicker(picker, layoutType = TimePickerLayoutType.Vertical)
                    if (!canSelect) Text("Choose a future publish time.")
                }
            },
            confirmButton = {
                TextButton(onClick = { onSelect(selected) }, enabled = canSelect) {
                    Text("Set date and time")
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
    }
}

internal fun scheduleInstant(dateMillis: Long, hour: Int, minute: Int, zone: ZoneId): Instant =
    Instant.ofEpochMilli(dateMillis).atOffset(ZoneOffset.UTC).toLocalDate()
        .atTime(hour, minute).atZone(zone).toInstant()

internal fun isValidFutureSchedule(selected: Instant, now: Instant): Boolean =
    selected.isAfter(now.plusSeconds(60))
