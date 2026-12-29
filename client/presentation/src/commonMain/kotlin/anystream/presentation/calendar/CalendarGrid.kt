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
package anystream.presentation.calendar

import anystream.models.MetadataId
import anystream.models.api.CalendarDownload
import anystream.models.api.CalendarEntry
import anystream.models.api.CalendarKind
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.minus
import kotlinx.datetime.plus

private const val DAYS_OF_WEEK = 7

/** The names of the columns, in their order. */
fun weekdaysFrom(firstDayOfWeek: DayOfWeek): List<DayOfWeek> =
    DayOfWeek.entries.let { days -> List(DAYS_OF_WEEK) { days[(firstDayOfWeek.ordinal + it) % DAYS_OF_WEEK] } }

/** The seven days of the week that has this day. */
fun LocalDate.week(firstDayOfWeek: DayOfWeek): List<LocalDate> {
    val first = minus((dayOfWeek.ordinal - firstDayOfWeek.ordinal).mod(DAYS_OF_WEEK), DateTimeUnit.DAY)
    return List(DAYS_OF_WEEK) { first.plus(it, DateTimeUnit.DAY) }
}

/** From four to six weeks. The first and the last one can have days of the months beside it. */
fun YearMonth.weeks(firstDayOfWeek: DayOfWeek): List<List<LocalDate>> =
    generateSequence(firstDay.week(firstDayOfWeek)) { week -> week.last().plus(1, DateTimeUnit.DAY).week(firstDayOfWeek) }
        .takeWhile { it.first() <= lastDay }
        .toList()

/** What people see of a release. */
enum class CalendarState(
    val label: String,
) {
    AVAILABLE("Available"),
    DOWNLOADING("Downloading"),
    MONITORED("Monitored"),

    /** It's monitored and out, but wasn't found yet. */
    MISSING("Missing"),
    UPCOMING("Upcoming"),

    /** It's out, but there is no file. */
    NOT_AVAILABLE("Not available"),
}

/** A movie or a show on one day. Several episodes of a season on the same day are one item. */
data class CalendarItem(
    /** Unique in the whole calendar. */
    val key: String,
    val kind: CalendarKind,
    val date: LocalDate,
    /** Of the movie or show. */
    val title: String,
    /** Like "S1 · E2 · Pilot", "S2 · E1–E8" or "Digital". */
    val details: String,
    /** "Season premiere" or "Season finale". */
    val tag: String?,
    val state: CalendarState,
    /** Like "Available" or "3 of 8 available". */
    val status: String,
    /** Whether it arrived since the user has looked at the new episodes last. */
    val isNew: Boolean,
    val isMine: Boolean,
    /** The page of the movie, episode or season. */
    val opens: MetadataId,
    /** The movie or show, whose poster belongs to it. */
    val posterId: MetadataId,
)

/** @param newIds the episodes that the user hasn't seen in the list of new ones. */
internal fun List<CalendarEntry>.toItems(
    today: LocalDate,
    newIds: Set<MetadataId> = emptySet(),
): List<CalendarItem> =
    // Newer servers can have other kinds.
    filter { it.kind != null }
        .groupBy { Triple(it.date, it.showId ?: it.metadataId, it.season) }
        .map { (_, entries) -> entries.toItem(today, newIds) }

private fun List<CalendarEntry>.toItem(
    today: LocalDate,
    newIds: Set<MetadataId>,
): CalendarItem {
    val first = first()
    val titleId = first.showId ?: first.metadataId
    val ids = map { it.metadataId }.distinct()
    val available = filter { it.isAvailable }.distinctBy { it.metadataId }.size
    val state = state(today)
    return CalendarItem(
        key = "${first.date}/$titleId/${first.season}",
        kind = checkNotNull(first.kind),
        date = first.date,
        title = first.showTitle ?: first.title,
        details = if (first.kind == CalendarKind.MOVIE) releasesText() else episodesText(),
        tag = when {
            any { it.isSeasonStart } -> "Season premiere"
            any { it.isSeasonEnd } -> "Season finale"
            else -> null
        },
        state = state,
        status = if (available in 1..<ids.size) "$available of ${ids.size} available" else state.label,
        isNew = any { it.metadataId in newIds },
        isMine = any { it.isMine },
        opens = ids.singleOrNull() ?: first.seasonId ?: titleId,
        posterId = titleId,
    )
}

/** What is still missing decides. The day has to be over where the user is, before something counts as missing. */
private fun List<CalendarEntry>.state(today: LocalDate): CalendarState {
    val missing = filterNot { it.isAvailable }
    val isOut = first().date < today
    val downloads = missing.mapNotNull { it.download }
    return when {
        missing.isEmpty() -> CalendarState.AVAILABLE
        CalendarDownload.DOWNLOADING in downloads -> CalendarState.DOWNLOADING
        isOut && CalendarDownload.MISSING in downloads -> CalendarState.MISSING
        downloads.isNotEmpty() -> CalendarState.MONITORED
        isOut -> CalendarState.NOT_AVAILABLE
        else -> CalendarState.UPCOMING
    }
}
