package org.wordpress.android.port

import androidx.annotation.StringRes
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

internal enum class StatsPeriod(@StringRes val label: Int, val unit: String) {
    Day(R.string.stats_day, "hour"),
    Week(R.string.stats_week, "day"),
    Month(R.string.stats_month, "day"),
    Year(R.string.stats_year, "month");

    private fun start(date: LocalDate): LocalDate = when (this) {
        Day -> date
        Week -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        Month -> date.withDayOfMonth(1)
        Year -> date.withDayOfYear(1)
    }

    fun range(today: LocalDate, offset: Long): StatsRange {
        val current = start(today)
        val start = shift(current, offset)
        return StatsRange(this, start, minOf(today, shift(start, 1).minusDays(1)))
    }

    private fun shift(date: LocalDate, offset: Long): LocalDate = when (this) {
        Day -> date.plusDays(offset)
        Week -> date.plusWeeks(offset)
        Month -> date.plusMonths(offset)
        Year -> date.plusYears(offset)
    }
}

internal data class StatsRange(val period: StatsPeriod, val start: LocalDate, val end: LocalDate)

internal enum class StatsMetric(val field: String, @StringRes val label: Int) {
    Views("views", R.string.stats_views),
    Visitors("visitors", R.string.stats_visitors),
    Likes("likes", R.string.stats_likes),
    Comments("comments", R.string.stats_comments),
    Posts("posts", R.string.stats_posts),
}

internal data class StatsPoint(val time: LocalDateTime, val value: Long)

internal data class StatsTraffic(
    val totals: Map<StatsMetric, Long>,
    val series: Map<StatsMetric, List<StatsPoint>>,
)

internal enum class StatsRanking(
    @StringRes val label: Int,
    val endpoint: String,
    val itemsKey: String,
    val nameKey: String,
    val valueKey: String = "views",
) {
    Posts(R.string.stats_top_posts, "top-posts", "postviews", "title"),
    Referrers(R.string.stats_referrers, "referrers", "groups", "name", "total"),
    Countries(R.string.stats_countries, "location-views/country", "views", "country_code"),
    Authors(R.string.stats_top_authors, "top-authors", "authors", "name"),
    Clicks(R.string.stats_clicks, "clicks", "clicks", "name"),
    SearchTerms(R.string.stats_search_terms, "search-terms", "search_terms", "term"),
    Downloads(R.string.stats_file_downloads, "file-downloads", "files", "filename", "downloads"),
    Videos(R.string.stats_video_plays, "video-plays", "plays", "title", "plays"),
}

internal data class StatsRow(val name: String, val count: Long)

internal fun rankingBarFraction(count: Long, maxCount: Long): Float =
    if (maxCount <= 0) 0f else (count.toDouble() / maxCount).coerceIn(0.0, 1.0).toFloat()

internal data class StatsOverview(
    val totals: Map<StatsMetric, Long>,
    val bestDay: LocalDate?,
    val bestDayViews: Long?,
)

internal data class StatsPopularTime(val weekday: DayOfWeek?, val hour: Int?)

internal interface StatsSource {
    fun today(): LocalDate
    suspend fun traffic(range: StatsRange): StatsTraffic
    suspend fun ranking(range: StatsRange, ranking: StatsRanking): List<StatsRow>
    suspend fun overview(): StatsOverview
    suspend fun popularTime(): StatsPopularTime
}

internal object DemoStats : StatsSource {
    override fun today(): LocalDate = LocalDate.now()

    override suspend fun traffic(range: StatsRange): StatsTraffic {
        val periods = when (range.period) {
            StatsPeriod.Day -> (0..23).map { range.start.atTime(it, 0) }.filter { it <= LocalDateTime.now() }
            StatsPeriod.Year -> List(range.end.monthValue) { range.start.plusMonths(it.toLong()).atStartOfDay() }
            else -> List(ChronoUnit.DAYS.between(range.start, range.end).toInt() + 1) {
                range.start.plusDays(it.toLong()).atStartOfDay()
            }
        }
        val series = StatsMetric.entries.associateWith { metric ->
            periods.mapIndexed { index, time ->
                val views = 22 + ((range.start.toEpochDay() + index * 17) % 61 + 61) % 61
                val value = when (metric) {
                    StatsMetric.Views -> views
                    StatsMetric.Visitors -> views * 2 / 3
                    StatsMetric.Likes -> views / 8
                    StatsMetric.Comments -> views / 18
                    StatsMetric.Posts -> if (index % 9 == 0) 1L else 0L
                }
                StatsPoint(time, value)
            }
        }
        return StatsTraffic(
            series.mapValues { (_, points) -> points.sumOf(StatsPoint::value) },
            if (range.period == StatsPeriod.Day) series.filterKeys { it == StatsMetric.Views } else series,
        )
    }

    override suspend fun ranking(range: StatsRange, ranking: StatsRanking): List<StatsRow> {
        val names = when (ranking) {
            StatsRanking.Posts -> listOf("A walk through the city", "Weekend photos", "Welcome to the demo")
            StatsRanking.Referrers -> listOf("Search Engines", "WordPress.com Reader", "Instagram")
            StatsRanking.Countries -> listOf("United States", "United Kingdom", "Canada")
            StatsRanking.Authors -> listOf("Alex", "Sam")
            StatsRanking.Clicks -> listOf("wordpress.org", "wordpress.com")
            StatsRanking.SearchTerms -> listOf("city walks", "weekend photography")
            StatsRanking.Downloads -> listOf("City walking map.pdf")
            StatsRanking.Videos -> emptyList()
        }
        val days = ChronoUnit.DAYS.between(range.start, range.end) + 1
        val baseline = 30 + Math.floorMod(range.start.toEpochDay(), 21)
        return names.mapIndexed { index, name -> StatsRow(name, days * baseline / (index + 1)) }
    }

    override suspend fun overview() = StatsOverview(
        mapOf(
            StatsMetric.Views to 18520,
            StatsMetric.Visitors to 12840,
            StatsMetric.Comments to 292,
            StatsMetric.Posts to 42,
        ),
        today().minusDays(12),
        1284,
    )

    override suspend fun popularTime() = StatsPopularTime(DayOfWeek.THURSDAY, 20)
}
