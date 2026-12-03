package org.wordpress.android.port

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import java.text.NumberFormat
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.coroutines.CancellationException
import org.json.JSONException

@Composable
internal fun StatsScreen(source: StatsSource?, back: () -> Unit, onCredentialsRejected: () -> Unit) {
    var insights by rememberSaveable { mutableStateOf(false) }
    var period by rememberSaveable { mutableStateOf(StatsPeriod.Week) }
    var offset by rememberSaveable { mutableStateOf(0L) }
    var metric by rememberSaveable { mutableStateOf(StatsMetric.Views) }
    var refresh by remember { mutableStateOf(0) }
    val stackedHeader = LocalDensity.current.fontScale >= 1.5f
    val scroll = key(insights) { rememberScrollState() }
    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
        if (stackedHeader) {
            StatsTitle(Modifier.padding(horizontal = 24.dp))
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = back, modifier = if (stackedHeader) Modifier.weight(1f) else Modifier) {
                Text(stringResource(R.string.stats_back))
            }
            if (!stackedHeader) {
                StatsTitle(Modifier.weight(1f).padding(horizontal = 12.dp))
            }
            if (source != null) {
                TextButton(
                    onClick = { refresh++ },
                    modifier = if (stackedHeader) Modifier.weight(1f) else Modifier,
                ) {
                    Text(stringResource(R.string.stats_refresh))
                }
            }
        }
        if (source == null) {
            Text(stringResource(R.string.stats_unavailable), Modifier.padding(24.dp))
            return
        }
        if (source === DemoStats) {
            Text(
                stringResource(R.string.stats_demo),
                Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        TabRow(selectedTabIndex = if (insights) 1 else 0) {
            Tab(selected = !insights, onClick = { insights = false }, text = { Text(stringResource(R.string.stats_traffic)) })
            Tab(selected = insights, onClick = { insights = true }, text = { Text(stringResource(R.string.stats_insights)) })
        }
        if (insights) {
            Insights(source, refresh, onCredentialsRejected)
        } else {
            Traffic(
                source = source,
                refresh = refresh,
                period = period,
                offset = offset,
                metric = metric,
                onCredentialsRejected = onCredentialsRejected,
                onSelectPeriod = { item ->
                    if (item != period) {
                        period = item
                        offset = 0
                    }
                },
                onNavigate = { offset += it },
                onSelectMetric = { metric = it },
            )
        }
    }
}

@Composable
private fun StatsTitle(modifier: Modifier) {
    Text(
        stringResource(R.string.stats_title),
        modifier,
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun Traffic(
    source: StatsSource,
    refresh: Int,
    period: StatsPeriod,
    offset: Long,
    metric: StatsMetric,
    onCredentialsRejected: () -> Unit,
    onSelectPeriod: (StatsPeriod) -> Unit,
    onNavigate: (Long) -> Unit,
    onSelectMetric: (StatsMetric) -> Unit,
) {
    var retry by remember { mutableStateOf(0) }
    val range = period.range(source.today(), offset)
    val traffic = statsResult(onCredentialsRejected, source, range, refresh, retry) { source.traffic(range) }
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            StatsPeriod.entries.forEach { item ->
                FilterChip(
                    selected = item == period,
                    onClick = { onSelectPeriod(item) },
                    label = { Text(stringResource(item.label)) },
                )
            }
        }
        Text(dateRangeLabel(range), style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ onNavigate(-1) }) { Text(stringResource(R.string.stats_previous_period)) }
            TextButton({ onNavigate(1) }, enabled = offset < 0) { Text(stringResource(R.string.stats_next_period)) }
        }
        StatsCard(stringResource(R.string.stats_traffic)) {
            StatsContent(traffic, { retry++ }) { data ->
                if (data.totals.isEmpty()) {
                    Text(stringResource(R.string.stats_empty_range))
                } else {
                    data.totals.entries.chunked(2).forEach { group ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            group.forEach { (item, count) ->
                                FilterChip(
                                    selected = item == metric,
                                    onClick = { onSelectMetric(item) },
                                    label = { Text("${stringResource(item.label)} ${formattedCount(count)}") },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (group.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                    val points = data.series[metric].orEmpty()
                    if (points.isEmpty()) Text(stringResource(R.string.stats_no_breakdown)) else StatsChart(points, range)
                }
            }
        }
        StatsRanking.entries.forEach { ranking ->
            key(ranking) {
                var cardRetry by remember { mutableStateOf(0) }
                val result = statsResult(onCredentialsRejected, source, range, refresh, cardRetry) { source.ranking(range, ranking) }
                StatsCard(stringResource(ranking.label)) {
                    StatsContent(result, { cardRetry++ }) { rows ->
                        if (rows.isEmpty()) {
                            Text(stringResource(R.string.stats_empty_ranking))
                        } else {
                            rows.forEach { row ->
                                val label = remember(row.name) {
                                    HtmlCompat.fromHtml(row.name, HtmlCompat.FROM_HTML_MODE_COMPACT).toString()
                                }
                                StatsValue(label, row.count)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Insights(source: StatsSource, refresh: Int, onCredentialsRejected: () -> Unit) {
    var overviewRetry by remember { mutableStateOf(0) }
    var timeRetry by remember { mutableStateOf(0) }
    val overview = statsResult(onCredentialsRejected, source, refresh, overviewRetry) { source.overview() }
    val time = statsResult(onCredentialsRejected, source, refresh, timeRetry) { source.popularTime() }
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatsCard(stringResource(R.string.stats_overview)) {
            StatsContent(overview, { overviewRetry++ }) { data ->
                data.totals.forEach { (metric, count) -> StatsValue(stringResource(metric.label), count) }
                if (data.bestDay != null && data.bestDayViews != null && data.bestDayViews > 0) {
                    Text(stringResource(R.string.stats_best_day, formatDate(data.bestDay), formattedCount(data.bestDayViews)))
                } else if (data.totals.isEmpty()) {
                    Text(stringResource(R.string.stats_empty_insight))
                }
            }
        }
        StatsCard(stringResource(R.string.stats_popular_time)) {
            StatsContent(time, { timeRetry++ }) { data ->
                data.weekday?.let {
                    Text(stringResource(R.string.stats_popular_day, it.getDisplayName(TextStyle.FULL, Locale.getDefault())))
                }
                data.hour?.let {
                    val hour = LocalTime.of(it, 0).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))
                    Text(stringResource(R.string.stats_popular_hour, hour))
                }
                if (data.weekday == null && data.hour == null) {
                    Text(stringResource(R.string.stats_empty_insight))
                }
            }
        }
    }
}

@Composable
private fun StatsChart(points: List<StatsPoint>, range: StatsRange) {
    var selection by remember(points) { mutableStateOf(points.lastIndex) }
    val selected = points[selection]
    val scale = points.maxOf(StatsPoint::value).coerceAtLeast(1).toFloat()
    val barColor = MaterialTheme.colorScheme.primary
    val backgroundBar = MaterialTheme.colorScheme.primaryContainer
    Canvas(
        Modifier.fillMaxWidth().height(128.dp).pointerInput(points) {
            detectTapGestures {
                selection = (it.x * points.size / size.width).toInt().coerceIn(points.indices)
            }
        },
    ) {
        val cell = size.width / points.size
        points.forEachIndexed { index, point ->
            val height = (size.height * (point.value.toFloat() / scale)).coerceAtLeast(2.dp.toPx())
            drawRect(
                color = if (index == selection) barColor else backgroundBar,
                topLeft = Offset(cell * index, size.height - height),
                size = Size(cell * 0.8f, height),
            )
        }
    }
    val label = when (range.period) {
        StatsPeriod.Day -> selected.time.toLocalTime().format(
            DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT),
        )
        StatsPeriod.Year -> selected.time.month.getDisplayName(TextStyle.FULL, Locale.getDefault())
        else -> formatDate(selected.time.toLocalDate())
    }
    val previousPoint = stringResource(R.string.stats_previous_point)
    val nextPoint = stringResource(R.string.stats_next_point)
    Text(
        stringResource(R.string.stats_chart_point, label, formattedCount(selected.value)),
        Modifier.semantics {
            liveRegion = LiveRegionMode.Polite
            customActions = buildList {
                if (selection > 0) {
                    add(CustomAccessibilityAction(previousPoint) {
                        selection--
                        true
                    })
                }
                if (selection < points.lastIndex) {
                    add(CustomAccessibilityAction(nextPoint) {
                        selection++
                        true
                    })
                }
            }
        },
    )
}

@Composable
private fun StatsCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            content()
        }
    }
}

@Composable
private fun StatsValue(label: String, count: Long) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f))
        Text(formattedCount(count), fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun <T> StatsContent(result: Result<T>?, retry: () -> Unit, content: @Composable (T) -> Unit) {
    if (result == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    val error = result.exceptionOrNull()
    if (error == null) {
        content(result.getOrThrow())
    } else {
        val message = when {
            error is StatsRequestException && error.status in 401..403 -> R.string.stats_not_authorized
            error is JSONException -> R.string.stats_bad_response
            else -> R.string.stats_could_not_load
        }
        Text(stringResource(message), color = MaterialTheme.colorScheme.error)
        TextButton(onClick = retry) { Text(stringResource(R.string.stats_retry)) }
    }
}

@Composable
private fun <T> statsResult(onCredentialsRejected: () -> Unit, vararg keys: Any, load: suspend () -> T): Result<T>? {
    var result by remember(*keys) { mutableStateOf<Result<T>?>(null) }
    LaunchedEffect(*keys) {
        result = try {
            Result.success(load())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (error is StatsRequestException && error.credentialsRejected) onCredentialsRejected()
            Result.failure(error)
        }
    }
    return result
}

@Composable
private fun dateRangeLabel(range: StatsRange): String =
    if (range.start == range.end) formatDate(range.start) else stringResource(
        R.string.stats_chart_range, formatDate(range.start), formatDate(range.end),
    )

private fun formatDate(date: LocalDate): String = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

private fun formattedCount(count: Long): String = NumberFormat.getIntegerInstance().format(count)
