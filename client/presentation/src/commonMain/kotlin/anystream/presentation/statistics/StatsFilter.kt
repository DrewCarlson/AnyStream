/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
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
package anystream.presentation.statistics

import anystream.models.LibraryId
import anystream.models.UserId
import anystream.models.api.StatsHours
import anystream.models.api.StatsKind
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsMethod
import anystream.models.api.StatsQuery
import anystream.models.api.StatsReason
import anystream.models.api.StatsUnit
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus

/** What the statistics are limited to, it stays when another tab, title or user is opened. */
data class StatsFilter(
    val range: StatsRange = StatsRange.AllTime,
    /** Only for the statistics of the server. */
    val userId: UserId? = null,
    val kind: StatsKind? = null,
    val libraryId: LibraryId? = null,
    val device: String? = null,
    val genre: String? = null,
    val hours: StatsHours? = null,
    val method: StatsMethod? = null,
    val reason: StatsReason? = null,
    val isRemote: Boolean? = null,
    val measure: StatsMeasure = StatsMeasure.TIME,
    val compares: Boolean = false,
) {
    /** Whether anything except the time is left out. */
    val isLimited: Boolean
        get() = kind != null || device != null || chipKinds.isNotEmpty()

    /** How many are chosen in the sheet with the filters. */
    val chosenCount: Int get() = listOfNotNull(kind ?: libraryId, device).size

    internal val chipKinds: List<StatsChipKind>
        get() = listOfNotNull(
            StatsChipKind.GENRE.takeIf { genre != null },
            StatsChipKind.HOURS.takeIf { hours != null },
            StatsChipKind.METHOD.takeIf { method != null },
            StatsChipKind.REASON.takeIf { reason != null },
            StatsChipKind.NETWORK.takeIf { isRemote != null },
            StatsChipKind.LIBRARY.takeIf { libraryId != null },
        )

    fun without(chip: StatsChipKind): StatsFilter =
        when (chip) {
            StatsChipKind.GENRE -> copy(genre = null)
            StatsChipKind.HOURS -> copy(hours = null)
            StatsChipKind.METHOD -> copy(method = null)
            StatsChipKind.REASON -> copy(reason = null)
            StatsChipKind.NETWORK -> copy(isRemote = null)
            StatsChipKind.LIBRARY -> copy(libraryId = null)
        }

    fun withoutChips(): StatsFilter = chipKinds.fold(this, StatsFilter::without)

    /** Everything again, of the same user. */
    fun reset() = StatsFilter(userId = userId, measure = measure)

    fun toQuery(
        zone: String,
        today: LocalDate,
        unit: StatsUnit? = null,
    ): StatsQuery {
        val days = range.days(today)
        return StatsQuery(
            zone = zone,
            from = days?.start,
            to = days?.endInclusive,
            userId = userId,
            kind = kind,
            libraryId = libraryId,
            device = device,
            genre = genre,
            hours = hours,
            method = method,
            reason = reason,
            isRemote = isRemote,
            measure = measure,
            compares = compares && range.before(today) != null,
            unit = unit,
        )
    }

    /** For the address on web, without what isn't limited. */
    fun toParameters(): Map<String, String> =
        listOfNotNull(
            range.toParameter()?.let { "time" to it },
            userId?.let { "user" to it.value },
            kind?.let { "media" to it.name.lowercase() },
            libraryId?.let { "library" to it.value },
            device?.let { "device" to it },
            genre?.let { "genre" to it },
            hours?.let { "hours" to "${it.weekday}-${it.hour}-${it.length}" },
            method?.let { "method" to it.name.lowercase() },
            reason?.let { "reason" to it.name.lowercase() },
            isRemote?.let { "network" to if (it) "remote" else "home" },
            measure.takeIf { it != StatsMeasure.TIME }?.let { "by" to it.name.lowercase() },
            if (compares) "compare" to "1" else null,
        ).toMap()

    companion object {
        /** Ignores what it can't read. */
        fun parse(parameters: Map<String, String>): StatsFilter {
            fun text(name: String): String? = parameters[name]?.takeIf(String::isNotBlank)
            return StatsFilter(
                range = text("time")?.let(::parseRange) ?: StatsRange.AllTime,
                userId = text("user")?.let(::UserId),
                kind = text("media").toEntry(StatsKind.entries),
                libraryId = text("library")?.let(::LibraryId),
                device = text("device"),
                genre = text("genre"),
                hours = text("hours")?.let(::parseHours),
                method = text("method").toEntry(StatsMethod.entries),
                reason = text("reason").toEntry(StatsReason.entries),
                isRemote = when (text("network")) {
                    "remote" -> true
                    "home" -> false
                    else -> null
                },
                measure = text("by").toEntry(StatsMeasure.entries) ?: StatsMeasure.TIME,
                compares = text("compare") == "1",
            )
        }
    }
}

internal fun <T : Enum<T>> String?.toEntry(entries: List<T>): T? = entries.firstOrNull { it.name.equals(this, ignoreCase = true) }

private fun parseHours(text: String): StatsHours? {
    val (weekday, hour, length) = text.split('-').map { it.toIntOrNull() ?: return null }.takeIf { it.size == 3 } ?: return null
    return StatsHours(weekday, hour, length).takeIf { weekday in 1..7 && hour in 0..23 && length in 1..2 }
}

private const val LAST_DAYS = "last"
private const val MAX_LAST_DAYS = 3660

private fun StatsRange.toParameter(): String? =
    when (this) {
        StatsRange.AllTime -> null

        is StatsRange.Last -> "$LAST_DAYS$days"

        // The other ones don't depend on today.
        else -> fixedDays()?.run { "${start}_$endInclusive" }
    }

private fun parseRange(text: String): StatsRange? {
    if (text.startsWith(LAST_DAYS)) {
        return text
            .removePrefix(LAST_DAYS)
            .toIntOrNull()
            ?.takeIf { it in 1..MAX_LAST_DAYS }
            ?.let(StatsRange::Last)
    }
    val (from, to) = text.split('_').map { LocalDate.parseOrNull(it) ?: return null }.takeIf { it.size == 2 } ?: return null
    return if (from <= to) StatsRange.of(from, to) else null
}

private fun LocalDate.Companion.parseOrNull(text: String): LocalDate? = runCatching { parse(text) }.getOrNull()

sealed interface StatsRange {
    data object AllTime : StatsRange

    /** Moves on with today, which is the last one. */
    data class Last(
        val days: Int,
    ) : StatsRange

    data class Year(
        val year: Int,
    ) : StatsRange

    data class Month(
        val year: Int,
        /** From 1 to 12. */
        val month: Int,
    ) : StatsRange

    data class Day(
        val date: LocalDate,
    ) : StatsRange

    data class Custom(
        val from: LocalDate,
        val to: LocalDate,
    ) : StatsRange

    /** The first and the last one, also when that is still to come. Null for all time. */
    fun days(today: LocalDate): ClosedRange<LocalDate>? = if (this is Last) today.minus(days - 1, DateTimeUnit.DAY)..today else fixedDays()

    /** Null when there is no such step. */
    fun moved(steps: Int): StatsRange? =
        when (this) {
            is Year -> {
                Year(year + steps)
            }

            is Month -> {
                val date = LocalDate(year, month, 1).plus(steps, DateTimeUnit.MONTH)
                Month(date.year, date.month.number)
            }

            is Day -> {
                Day(date.plus(steps, DateTimeUnit.DAY))
            }

            AllTime, is Last, is Custom -> {
                null
            }
        }

    /** What it can be compared with: the month or year before, or as many days. Null for all time and a single day. */
    fun before(today: LocalDate): StatsRange? =
        when (this) {
            AllTime, is Day -> {
                null
            }

            is Year, is Month -> {
                moved(-1)
            }

            is Last, is Custom -> {
                days(today)?.run {
                    val length = start.daysUntil(endInclusive) + 1
                    Custom(start.minus(length, DateTimeUnit.DAY), start.minus(1, DateTimeUnit.DAY))
                }
            }
        }

    /** From all time down to this one, which is last. */
    fun path(): List<StatsRange> =
        when (this) {
            AllTime -> listOf(AllTime)
            is Year, is Last, is Custom -> listOf(AllTime, this)
            is Month -> listOf(AllTime, Year(year), this)
            is Day -> listOf(AllTime, Year(date.year), Month(date.year, date.month.number), this)
        }

    companion object {
        /** A whole month or year becomes one, so that it has a name and steps. */
        fun of(
            from: LocalDate,
            to: LocalDate,
        ): StatsRange =
            when {
                from == to -> Day(from)
                Year(from.year).fixedDays() == from..to -> Year(from.year)
                Month(from.year, from.month.number).fixedDays() == from..to -> Month(from.year, from.month.number)
                else -> Custom(from, to)
            }
    }
}

private fun StatsRange.fixedDays(): ClosedRange<LocalDate>? =
    when (this) {
        StatsRange.AllTime, is StatsRange.Last -> {
            null
        }

        is StatsRange.Year -> {
            LocalDate(year, 1, 1)..LocalDate(year, 12, 31)
        }

        is StatsRange.Month -> {
            val first = LocalDate(year, month, 1)
            first..first.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
        }

        is StatsRange.Day -> {
            date..date
        }

        is StatsRange.Custom -> {
            from..to
        }
    }
