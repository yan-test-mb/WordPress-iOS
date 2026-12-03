package org.wordpress.android.port

import java.io.IOException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class WordPressComStats(
    private val siteId: Long,
    private val accessToken: String,
    private val timeZone: ZoneId = ZoneId.systemDefault(),
    client: OkHttpClient = OkHttpClient(),
    private val apiRoot: HttpUrl = "https://public-api.wordpress.com/rest/v1.1/".toHttpUrl(),
) : StatsSource {
    private val client = client.newBuilder().followRedirects(false).build()

    init {
        require(siteId > 0)
        require(accessToken.isNotBlank())
    }

    override fun today(): LocalDate = LocalDate.now(timeZone)

    override suspend fun traffic(range: StatsRange): StatsTraffic = coroutineScope {
        if (range.period == StatsPeriod.Day) {
            // The hourly endpoint only provides views; totals come from the daily response.
            val hourly = async { visits(range, "hour") }
            val daily = async { visits(range, "day") }
            StatsTraffic(totals(daily.await()), hourly.await())
        } else {
            val series = visits(range, range.period.unit)
            StatsTraffic(totals(series), series)
        }
    }

    private suspend fun visits(range: StatsRange, unit: String): Map<StatsMetric, List<StatsPoint>> {
        val data = request(
            "visits",
            rangeQuery(range, unit) + mapOf(
                "quantity" to "0",
                "stat_fields" to StatsMetric.entries.joinToString(",") { it.field },
            ),
        )
        return parseStatsSeries(data, range, LocalDateTime.now(timeZone))
    }

    override suspend fun ranking(range: StatsRange, ranking: StatsRanking): List<StatsRow> {
        val query = rangeQuery(range, "day") + mapOf("summarize" to "true", "max" to "10")
        val options = if (ranking == StatsRanking.Posts) mapOf("skip_archives" to "1") else emptyMap()
        return parseStatsRanking(request(ranking.endpoint, query + options), ranking).take(10)
    }

    override suspend fun overview(): StatsOverview {
        val stats = request("", mapOf("max" to "10")).getJSONObject("stats")
        return StatsOverview(
            StatsMetric.entries.mapNotNull { metric -> stats.count(metric.field)?.let { metric to it } }.toMap(),
            stats.string("views_best_day")?.let(::parseDate),
            stats.count("views_best_day_total"),
        )
    }

    override suspend fun popularTime(): StatsPopularTime {
        val data = request("insights", mapOf("max" to "10"))
        val weekday = data.count("highest_day_of_week")?.takeIf { it in 0..6 }
        val hour = data.count("highest_hour")?.takeIf { it in 0..23 }
        return StatsPopularTime(
            if ((data.optDouble("highest_day_percent", 0.0)) > 0) weekday?.let { DayOfWeek.of(it.toInt() + 1) } else null,
            if ((data.optDouble("highest_hour_percent", 0.0)) > 0) hour?.toInt() else null,
        )
    }

    private suspend fun request(endpoint: String, query: Map<String, String>): JSONObject =
        suspendCancellableCoroutine { continuation ->
            val url = apiRoot.newBuilder().addPathSegments("sites/$siteId/stats/")
                .apply {
                    if (endpoint.isNotEmpty()) addPathSegments("$endpoint/")
                    addQueryParameter("locale", Locale.getDefault().toLanguageTag())
                    query.forEach { (key, value) -> addQueryParameter(key, value) }
                }
                .build()
            val call = client.newCall(
                Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer $accessToken")
                    .build(),
            )
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, error: IOException) {
                    continuation.resumeWith(Result.failure(error))
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching {
                        response.use {
                            if (!it.isSuccessful) {
                                throw StatsRequestException(
                                    it.code,
                                    it.code == 401 || rejectedWordPressComToken(it.wordPressErrorBody()),
                                )
                            }
                            JSONObject(it.body?.string() ?: throw IOException("Missing stats response"))
                        }
                    })
                }
            })
        }
}

internal class StatsRequestException(
    val status: Int,
    val credentialsRejected: Boolean,
) : IOException("Stats HTTP $status")

private fun rangeQuery(range: StatsRange, unit: String): Map<String, String> = mapOf(
    "period" to unit,
    "unit" to unit,
    "start_date" to if (unit == "hour") "${range.start} 00:00:00" else range.start.toString(),
    "date" to if (unit == "hour") "${range.end} 23:59:59" else range.end.toString(),
)

private fun totals(series: Map<StatsMetric, List<StatsPoint>>): Map<StatsMetric, Long> =
    series.filterValues { it.isNotEmpty() }.mapValues { (_, values) -> values.sumOf(StatsPoint::value) }

internal fun parseStatsSeries(
    data: JSONObject,
    range: StatsRange,
    now: LocalDateTime,
): Map<StatsMetric, List<StatsPoint>> {
    val fields = data.getJSONArray("fields")
    val indexes = (0 until fields.length()).associateBy(fields::getString)
    val periodIndex = indexes["period"] ?: throw JSONException("Missing period field")
    val rows = data.getJSONArray("data")
    return StatsMetric.entries.mapNotNull { metric ->
        val valueIndex = indexes[metric.field] ?: return@mapNotNull null
        val points = (0 until rows.length()).mapNotNull { index ->
            val row = rows.getJSONArray(index)
            val period = row.optString(periodIndex)
            val date = parseDate(period.substringBefore(' ')) ?: return@mapNotNull null
            if (date !in range.start..range.end || date > now.toLocalDate()) return@mapNotNull null
            val time = period.substringAfter(' ', "")
            val dateTime = if (time.isEmpty()) {
                date.atStartOfDay()
            } else {
                try {
                    LocalDateTime.parse("${date}T$time")
                } catch (_: DateTimeParseException) {
                    return@mapNotNull null
                }
            }
            if (dateTime > now) return@mapNotNull null
            val value = row.optString(valueIndex).toLongOrNull()?.takeIf { it >= 0 } ?: return@mapNotNull null
            StatsPoint(dateTime, value)
        }.sortedBy(StatsPoint::time)
        metric to points
    }.toMap()
}

internal fun parseStatsRanking(data: JSONObject, ranking: StatsRanking): List<StatsRow> {
    // WordPress.com sends a null summary for periods before a site existed.
    val summary = data.optJSONObject("summary") ?: data.optJSONObject("days")?.let { days ->
        days.keys().asSequence().firstOrNull()?.let(days::optJSONObject)
    } ?: if (data.has("summary") && data.isNull("summary")) {
        return emptyList()
    } else {
        throw JSONException("Missing ranking summary")
    }
    val items = when (val value = summary.get(ranking.itemsKey)) {
        is JSONArray -> (0 until value.length()).map(value::getJSONObject)
        is JSONObject -> value.keys().asSequence().map(value::getJSONObject).toList()
        else -> throw JSONException("Unexpected ranking items")
    }
    val countries = data.optJSONObject("country-info")
    return items.mapNotNull { item ->
        val name = item.string(ranking.nameKey) ?: return@mapNotNull null
        val count = item.count(ranking.valueKey) ?: return@mapNotNull null
        val label = if (ranking == StatsRanking.Countries) {
            countries?.optJSONObject(name)?.string("country_full") ?: name
        } else {
            name
        }
        StatsRow(label, count)
    }.sortedWith(compareByDescending<StatsRow> { it.count }.thenBy { it.name })
}

private fun JSONObject.string(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

private fun JSONObject.count(key: String): Long? = string(key)?.toLongOrNull()?.takeIf { it >= 0 }

private fun parseDate(value: String): LocalDate? = try {
    LocalDate.parse(value)
} catch (_: DateTimeParseException) {
    null
}
