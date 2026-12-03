package org.wordpress.android.port.editor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerLayoutType
import androidx.compose.material3.TimePickerState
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import java.text.DateFormatSymbols
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Date
import java.util.TimeZone
import org.wordpress.android.port.R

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
        val useTimeMenus = compact || configuration.fontScale > 1f
        AlertDialog(
            onDismissRequest = onDismiss,
            modifier = if (compact) Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 16.dp) else Modifier,
            properties = DialogProperties(usePlatformDefaultWidth = !compact),
            title = { Text("Select time") },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    if (useTimeMenus) {
                        ScheduleTimeMenus(picker)
                    } else {
                        TimePicker(picker, layoutType = TimePickerLayoutType.Vertical)
                    }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleTimeMenus(picker: TimePickerState) {
    val locale = LocalConfiguration.current.locales[0]
    val hourFormat = NumberFormat.getIntegerInstance(locale).apply { minimumIntegerDigits = if (picker.is24hour) 2 else 1 }
    val minuteFormat = NumberFormat.getIntegerInstance(locale).apply { minimumIntegerDigits = 2 }
    val afternoon = picker.hour >= 12
    val hour = if (picker.is24hour) picker.hour else (picker.hour + 11) % 12 + 1
    ScheduleTimeMenu(
        stringResource(R.string.schedule_hour), hour,
        if (picker.is24hour) 0..23 else 1..12, { hourFormat.format(it) },
    ) { picker.hour = if (picker.is24hour) it else it % 12 + if (afternoon) 12 else 0 }
    ScheduleTimeMenu(stringResource(R.string.schedule_minute), picker.minute, 0..59, { minuteFormat.format(it) }) {
        picker.minute = it
    }
    if (!picker.is24hour) {
        val periods = DateFormatSymbols.getInstance(locale).amPmStrings
        ScheduleTimeMenu(stringResource(R.string.schedule_period), if (afternoon) 1 else 0, 0..1, { periods[it] }) {
            picker.hour = picker.hour % 12 + it * 12
        }
    }
}

@Composable
private fun ScheduleTimeMenu(
    label: String,
    value: Int,
    options: IntRange,
    format: (Int) -> String,
    select: (Int) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Box {
        FilledTonalButton(onClick = { expanded = true }) {
            Text(stringResource(R.string.schedule_time_value, label, format(value)))
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }, modifier = Modifier.heightIn(max = 240.dp)) {
            for (option in options) {
                DropdownMenuItem(
                    text = { Text(format(option)) },
                    onClick = {
                        select(option)
                        expanded = false
                    },
                    modifier = Modifier.semantics { selected = option == value },
                )
            }
        }
    }
}

internal fun scheduleInstant(dateMillis: Long, hour: Int, minute: Int, zone: ZoneId): Instant =
    Instant.ofEpochMilli(dateMillis).atOffset(ZoneOffset.UTC).toLocalDate()
        .atTime(hour, minute).atZone(zone).toInstant()

internal fun isValidFutureSchedule(selected: Instant, now: Instant): Boolean =
    selected.isAfter(now.plusSeconds(60))
