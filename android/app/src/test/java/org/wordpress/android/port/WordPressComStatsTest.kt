package org.wordpress.android.port

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WordPressComStatsTest {
    @Test
    fun calendarRangesStopAtTodayAndNavigateAcrossLeapDay() {
        val today = LocalDate.parse("2024-03-06")
        assertEquals(
            StatsRange(StatsPeriod.Week, LocalDate.parse("2024-03-04"), today),
            StatsPeriod.Week.range(today, 0),
        )
        assertEquals(
            StatsRange(StatsPeriod.Month, LocalDate.parse("2024-02-01"), LocalDate.parse("2024-02-29")),
            StatsPeriod.Month.range(today, -1),
        )
        assertEquals(LocalDate.parse("2024-01-01"), StatsPeriod.Year.range(today, 0).start)
        assertEquals(today, StatsPeriod.Year.range(today, 0).end)
        assertEquals(LocalDate.parse("2023-12-31"), StatsPeriod.Year.range(today, -1).end)
        assertEquals(today.minusDays(1), StatsPeriod.Day.range(today, -1).start)
    }

    @Test
    fun parsesFieldsByNameAndIgnoresFutureRowsAndMissingCounts() {
        val today = LocalDate.parse("2025-03-01")
        val data = JSONObject("""
            {"fields":["likes","views","period","comments"],"data":[
                [null,22,"2025-03-01 13:00:00",0],
                [null,0,"2025-03-01 08:00:00",null],
                [6,8,"2025-02-28 08:00:00",4],
                [0,99,"2025-03-01 18:00:00",0],
                [0,99,"not a date",0]
            ]}
        """.trimIndent())
        val series = parseStatsSeries(data, StatsPeriod.Day.range(today, 0), today.atTime(14, 0))
        assertEquals(
            listOf(StatsPoint(today.atTime(8, 0), 0), StatsPoint(today.atTime(13, 0), 22)),
            series[StatsMetric.Views],
        )
        assertEquals(emptyList<StatsPoint>(), series[StatsMetric.Likes])
        assertEquals(listOf(StatsPoint(today.atTime(13, 0), 0)), series[StatsMetric.Comments])
        assertFalse(series.containsKey(StatsMetric.Visitors))
    }

    @Test
    fun parsesRankedCountriesUsingMetadataAndHandlesEmptyPeriods() {
        val countries = JSONObject("""
            {"summary":{"views":{"5":{"country_code":"XX","views":14},"2":{"country_code":"US","views":40}}},
             "country-info":{"US":{"country_full":"United States"}}}
        """.trimIndent())
        assertEquals(
            listOf(StatsRow("United States", 40), StatsRow("XX", 14)),
            parseStatsRanking(countries, StatsRanking.Countries),
        )
        val legacyReferrers = JSONObject("""{"days":{"2025-03-01":{"groups":[{"name":"Reader","total":10}]}}}""")
        assertEquals(listOf(StatsRow("Reader", 10)), parseStatsRanking(legacyReferrers, StatsRanking.Referrers))
        assertTrue(parseStatsRanking(JSONObject("""{"summary":null}"""), StatsRanking.Countries).isEmpty())
    }

    @Test
    fun loadsHourlyViewsWithSeparateDailyTotals() = runBlocking {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.requestUrl?.queryParameter("unit") == "hour") {
                        json("""{"fields":["period","views"],"data":[["2025-03-01 11:00:00",5]]}""")
                    } else {
                        json("""{"fields":["period","views","visitors","likes","comments","posts"],"data":[["2025-03-01",42,30,2,4,1]]}""")
                    }
            }
            val source = source(server)
            val date = LocalDate.parse("2025-03-01")
            val traffic = source.traffic(StatsPeriod.Day.range(date, 0))
            assertEquals(
                mapOf(
                    StatsMetric.Views to 42L, StatsMetric.Visitors to 30L, StatsMetric.Likes to 2L,
                    StatsMetric.Comments to 4L, StatsMetric.Posts to 1L,
                ),
                traffic.totals,
            )
            assertEquals(
                listOf(StatsPoint(LocalDateTime.parse("2025-03-01T11:00"), 5)),
                traffic.series[StatsMetric.Views],
            )
            val requests = List(2) { checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)) }
                .associateBy { it.requestUrl?.queryParameter("unit") }
            assertEquals(setOf("hour", "day"), requests.keys)
            requests.values.forEach {
                assertEquals("GET", it.method)
                assertEquals("/rest/v1.1/sites/123/stats/visits/", it.requestUrl?.encodedPath)
                assertEquals("Bearer fixture-token", it.getHeader("Authorization"))
                assertEquals("views,visitors,likes,comments,posts", it.requestUrl?.queryParameter("stat_fields"))
            }
            assertEquals("2025-03-01 00:00:00", requests["hour"]?.requestUrl?.queryParameter("start_date"))
            assertEquals("2025-03-01", requests["day"]?.requestUrl?.queryParameter("date"))
        }
    }

    @Test
    fun requestsSummarizedRankingsAndParsesLegacyInsights() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(json("""{"summary":{"postviews":[{"title":"Hello world","views":24}]}}"""))
            server.enqueue(json("""{"stats":{"views":1300,"visitors":422,"views_best_day":"2025-03-01","views_best_day_total":90}}"""))
            server.enqueue(json("""{"highest_day_of_week":6,"highest_day_percent":32,"highest_hour":20,"highest_hour_percent":18}"""))
            val source = source(server)
            val month = StatsPeriod.Month.range(LocalDate.parse("2025-03-15"), 0)
            assertEquals(listOf(StatsRow("Hello world", 24)), source.ranking(month, StatsRanking.Posts))
            val ranking = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)?.requestUrl)
            assertEquals("/rest/v1.1/sites/123/stats/top-posts/", ranking.encodedPath)
            assertEquals("day", ranking.queryParameter("period"))
            assertEquals("true", ranking.queryParameter("summarize"))
            assertEquals("1", ranking.queryParameter("skip_archives"))
            assertEquals("2025-03-01", ranking.queryParameter("start_date"))
            assertEquals("2025-03-15", ranking.queryParameter("date"))
            assertEquals(
                StatsOverview(
                    mapOf(StatsMetric.Views to 1300L, StatsMetric.Visitors to 422L),
                    LocalDate.parse("2025-03-01"), 90,
                ),
                source.overview(),
            )
            assertEquals("/rest/v1.1/sites/123/stats/", server.takeRequest(5, TimeUnit.SECONDS)?.requestUrl?.encodedPath)
            assertEquals(StatsPopularTime(DayOfWeek.SUNDAY, 20), source.popularTime())
            assertEquals("/rest/v1.1/sites/123/stats/insights/", server.takeRequest(5, TimeUnit.SECONDS)?.requestUrl?.encodedPath)
        }
    }

    @Test
    fun keepsPermissionFailuresDistinctFromEmptyStats() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403))
            val error = assertThrows(StatsRequestException::class.java) {
                runBlocking { source(server).overview() }
            }
            assertEquals(403, error.status)
            assertFalse(error.credentialsRejected)
        }
    }

    @Test
    fun recognizesRejectedOAuthCredentials() {
        MockWebServer().use { server ->
            for ((status, body) in listOf(401 to "{}", 400 to """{"error":"invalid_token"}""")) {
                server.enqueue(json(body).setResponseCode(status))
                val error = assertThrows(StatsRequestException::class.java) {
                    runBlocking { source(server).overview() }
                }
                assertEquals(status, error.status)
                assertTrue(error.credentialsRejected)
            }
        }
    }

    private fun source(server: MockWebServer) =
        WordPressComStats(123, "fixture-token", ZoneOffset.UTC, apiRoot = server.url("/rest/v1.1/"))

    private fun json(body: String): MockResponse =
        MockResponse().setHeader("Content-Type", "application/json").setBody(body)
}
