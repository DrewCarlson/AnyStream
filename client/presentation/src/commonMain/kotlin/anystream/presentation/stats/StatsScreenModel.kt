/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.presentation.stats

import anystream.models.MetadataId
import anystream.models.api.HistoryEntry
import anystream.models.api.PersonalStats
import anystream.models.asFriendlyString
import anystream.presentation.core.ScreenModel
import anystream.presentation.history.heading
import anystream.presentation.media.toDateString
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

private const val RECENT_DAYS = 30
private val DAY_PARTS = listOf("Night", "Morning", "Afternoon", "Evening")

data class StatsScreenModel(
    /** Null for the last 30 days. */
    val year: Int? = null,
    /** What can be chosen, the newest is first. */
    val years: List<Int> = emptyList(),
    /** Null until they are loaded. */
    val stats: PersonalStats? = null,
    val hasFailed: Boolean = false,
    val onSelectYear: (year: Int?) -> Unit = {},
    val onRetry: () -> Unit = {},
) : ScreenModel {
    val periods: List<Pair<Int?, String>>
        get() = listOf(null to "Last $RECENT_DAYS days") + years.map { it to "$it" }
}

/** One number of the statistics. */
data class StatsFact(
    val label: String,
    val value: String,
    val detail: String,
)

data class StatsSection(
    val title: String,
    val rows: List<StatsRow>,
)

/**
 * @property share how it compares to the most in its section, null for what isn't compared.
 * @property metadataId of the title to open.
 */
data class StatsRow(
    val label: String,
    val value: String,
    val share: Float? = null,
    val metadataId: MetadataId? = null,
)

/** The first and the last day. */
internal fun statsPeriod(
    year: Int?,
    today: LocalDate,
): Pair<LocalDate, LocalDate> =
    if (year == null) {
        today.minus(DatePeriod(days = RECENT_DAYS - 1)) to today
    } else {
        LocalDate(year, 1, 1) to LocalDate(year, 12, 31)
    }

/** Like "12 days, 4 hours" or "1 hour, 20 minutes". */
fun Duration.toSentence(): String =
    toComponents { days, hours, minutes, _, _ ->
        val parts = if (days > 0) {
            listOf(days to "day", hours.toLong() to "hour")
        } else {
            listOf(hours.toLong() to "hour", minutes.toLong() to "minute")
        }
        parts
            .filter { (count, _) -> count > 0 }
            .joinToString { (count, unit) -> plural(count, unit) }
            .ifEmpty { "Less than a minute" }
    }

val PersonalStats.facts: List<StatsFact>
    get() = listOfNotNull(
        StatsFact("Movies", "$movies", "finished"),
        StatsFact("Episodes", "$episodes", "finished"),
        StatsFact("Shows", "$shows", "watched"),
        StatsFact("Longest streak", plural(longestStreak.toLong(), "day"), "in a row"),
        longestDay?.run { StatsFact("Longest day", watched.label, "on ${date.toDateString()}") },
    )

/** @param year that the statistics are about, null for the last 30 days. */
fun PersonalStats.sections(
    year: Int?,
    zone: TimeZone = TimeZoneContext.System.currentTimeZone(),
): List<StatsSection> {
    val watchedByMonth = months.associate { it.month to it.watched }
    val monthRows = Month.entries.map { it.name.toLabel() to (watchedByMonth[it.number] ?: Duration.ZERO) }
    val dayParts = hours.chunked(24 / DAY_PARTS.size) { it.fold(Duration.ZERO, Duration::plus) }
    return listOf(
        StatsSection("Top shows", topShows.toRows({ it.title.ifEmpty { "Unknown title" } }, { it.watched }, { it.metadataId })),
        StatsSection("Top movies", topMovies.toRows({ it.title.ifEmpty { "Unknown title" } }, { it.watched }, { it.metadataId })),
        StatsSection("Top genres", topGenres.toRows({ it.name }, { it.watched })),
        StatsSection("First and last watched", listOfNotNull(first, last).distinctBy { it.id }.map { it.toRow(zone) }),
        StatsSection("Months", if (year == null) emptyList() else monthRows.toRows({ it.first }, { it.second })),
        StatsSection(
            "Days of the week",
            DayOfWeek.entries
                .map { it.name.toLabel() }
                .zip(weekdays)
                .toRows({ it.first }, { it.second }),
        ),
        StatsSection("Time of day", DAY_PARTS.zip(dayParts).toRows({ it.first }, { it.second })),
    ).filter { it.rows.isNotEmpty() }
}

private fun <T> List<T>.toRows(
    label: (T) -> String,
    watched: (T) -> Duration,
    metadataId: (T) -> MetadataId? = { null },
): List<StatsRow> {
    val most = maxOfOrNull(watched)?.takeIf { it > Duration.ZERO } ?: return emptyList()
    return map { StatsRow(label(it), watched(it).label, (watched(it) / most).toFloat(), metadataId(it)) }
}

private fun HistoryEntry.toRow(zone: TimeZone) =
    StatsRow(heading, startedAt.toLocalDateTime(zone).date.toDateString(), metadataId = metadataId)

private val Duration.label: String get() = if (this < 1.minutes) "0 min" else asFriendlyString()

private fun String.toLabel(): String = lowercase().replaceFirstChar(Char::uppercase)

private fun plural(
    count: Long,
    unit: String,
): String = if (count == 1L) "1 $unit" else "$count ${unit}s"
