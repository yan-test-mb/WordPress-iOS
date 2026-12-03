package org.wordpress.android.port

import android.text.BidiFormatter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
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
    val scroll = key(insights) { rememberScrollState() }
    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
        StatsHeader(back, onRefresh = if (source != null) ({ refresh++ }) else null)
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
private fun StatsHeader(back: () -> Unit, onRefresh: (() -> Unit)?) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 360.dp || LocalDensity.current.fontScale >= 1.5f
        Column {
            if (stacked) {
                StatsTitle(Modifier.fillMaxWidth().padding(horizontal = 16.dp), TextAlign.Center)
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = back, modifier = if (stacked) Modifier.weight(1f) else Modifier) {
                    Text(stringResource(R.string.stats_back))
                }
                if (!stacked) {
                    StatsTitle(Modifier.weight(1f).padding(horizontal = 12.dp))
                }
                if (onRefresh != null) {
                    TextButton(onClick = onRefresh, modifier = if (stacked) Modifier.weight(1f) else Modifier) {
                        Text(stringResource(R.string.stats_refresh))
                    }
                }
            }
        }
    }
}

@Composable
private fun StatsTitle(modifier: Modifier, alignment: TextAlign = TextAlign.Start) {
    Text(
        stringResource(R.string.stats_title),
        modifier.semantics { heading() },
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.Bold,
        textAlign = alignment,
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
    var selectedTime by key(range.period, range.start, metric) { rememberSaveable { mutableStateOf<String?>(null) } }
    val traffic = statsResult(onCredentialsRejected, source, range, refresh, retry) { source.traffic(range) }
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            StatsPeriod.entries.forEach { item ->
                FilterChip(
                    selected = item == period,
                    onClick = { onSelectPeriod(item) },
                    label = { Text(stringResource(item.label)) },
                )
            }
        }
        Text(dateRangeLabel(range), style = MaterialTheme.typography.titleMedium)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ onNavigate(-1) }) { Text(stringResource(R.string.stats_previous_period)) }
            TextButton({ onNavigate(1) }, enabled = offset < 0) { Text(stringResource(R.string.stats_next_period)) }
        }
        StatsCard(stringResource(R.string.stats_traffic)) {
            StatsContent(traffic, { retry++ }) { data ->
                if (data.totals.isEmpty()) {
                    Text(stringResource(R.string.stats_empty_range))
                } else {
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        maxItemsInEachRow = 2,
                    ) {
                        data.totals.forEach { (item, count) ->
                            FilterChip(
                                selected = item == metric,
                                onClick = { onSelectMetric(item) },
                                label = { Text("${stringResource(item.label)} ${displayCount(count)}") },
                            )
                        }
                    }
                    val points = data.series[metric].orEmpty()
                    if (points.isEmpty()) {
                        Text(stringResource(R.string.stats_no_breakdown))
                    } else {
                        StatsChart(points, range, selectedTime) { selectedTime = it }
                    }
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
                            val maxCount = rows.maxOf(StatsRow::count)
                            rows.forEach { row ->
                                val label = remember(row.name) {
                                    HtmlCompat.fromHtml(row.name, HtmlCompat.FROM_HTML_MODE_COMPACT).toString()
                                }
                                RankingRow(label, row.count, maxCount)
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
                    Text(stringResource(R.string.stats_best_day, formatDate(data.bestDay), displayCount(data.bestDayViews)))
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
                    val hour = formatTime(LocalTime.of(it, 0))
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
private fun StatsChart(points: List<StatsPoint>, range: StatsRange, selectedTime: String?, select: (String) -> Unit) {
    val selection = points.indexOfFirst { it.time.toString() == selectedTime }.takeIf { it >= 0 } ?: points.lastIndex
    val onTouchSelect by rememberUpdatedState(select)
    val selected = points[selection]
    val scale = points.maxOf(StatsPoint::value).coerceAtLeast(1).toFloat()
    val barColor = MaterialTheme.colorScheme.primary
    val backgroundBar = MaterialTheme.colorScheme.primaryContainer
    Canvas(
        Modifier.fillMaxWidth().height(128.dp).pointerInput(points) {
            detectTapGestures {
                val index = (it.x * points.size / size.width).toInt().coerceIn(points.indices)
                onTouchSelect(points[index].time.toString())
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
        StatsPeriod.Day -> formatTime(selected.time.toLocalTime())
        StatsPeriod.Year -> selected.time.month.getDisplayName(TextStyle.FULL, Locale.getDefault())
        else -> formatDate(selected.time.toLocalDate())
    }
    val previousPoint = stringResource(R.string.stats_previous_point)
    val nextPoint = stringResource(R.string.stats_next_point)
    Text(
        stringResource(R.string.stats_chart_point, label, displayCount(selected.value)),
        Modifier.semantics {
            liveRegion = LiveRegionMode.Polite
            customActions = buildList {
                if (selection > 0) {
                    add(CustomAccessibilityAction(previousPoint) {
                        select(points[selection - 1].time.toString())
                        true
                    })
                }
                if (selection < points.lastIndex) {
                    add(CustomAccessibilityAction(nextPoint) {
                        select(points[selection + 1].time.toString())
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
private fun RankingRow(label: String, count: Long, maxCount: Long) {
    val barColor = MaterialTheme.colorScheme.primary
    val fraction = rankingBarFraction(count, maxCount)
    StatsValue(
        label,
        count,
        Modifier.fillMaxWidth()
            .heightIn(min = 52.dp)
            .semantics(mergeDescendants = true) {}
            .drawBehind {
                val width = (size.width * fraction).coerceAtLeast(8.dp.toPx()).coerceAtMost(size.width)
                val rtl = layoutDirection == LayoutDirection.Rtl
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(barColor.copy(alpha = 0.06f), barColor.copy(alpha = 0.12f)),
                        startX = if (rtl) size.width else 0f,
                        endX = if (rtl) 0f else size.width,
                    ),
                    topLeft = Offset(if (rtl) size.width - width else 0f, 0f),
                    size = Size(width, size.height),
                    cornerRadius = CornerRadius(12.dp.toPx()),
                )
            }
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

@Composable
private fun StatsValue(label: String, count: Long, modifier: Modifier = Modifier.fillMaxWidth()) {
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Text(displayCount(count), fontWeight = FontWeight.SemiBold)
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
private fun dateRangeLabel(range: StatsRange): String {
    val start = formatDate(range.start)
    if (range.start == range.end) return start
    val english = BidiFormatter.getInstance(Locale.ENGLISH)
    return stringResource(
        R.string.stats_chart_range, english.unicodeWrap(start), english.unicodeWrap(formatDate(range.end)),
    )
}

@Composable
private fun formatDate(date: LocalDate): String = date.format(
    DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withDisplayLocale(LocalConfiguration.current.locales[0]),
)

@Composable
private fun formatTime(time: LocalTime): String = time.format(
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withDisplayLocale(LocalConfiguration.current.locales[0]),
)
