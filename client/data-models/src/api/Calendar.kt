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
package anystream.models.api

import anystream.models.MetadataId
import anystream.models.ReleaseDateType
import anystream.models.ReleaseDateTypeSerializer
import anystream.models.TolerantEnumSerializer
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** The longest period that the calendar returns at once. */
const val CALENDAR_DAYS_MAX = 62

enum class CalendarKind {
    MOVIE,
    EPISODE,
}

internal object CalendarKindSerializer : TolerantEnumSerializer<CalendarKind>(CalendarKind.entries)

enum class CalendarScope {
    /** Every title that the user can see and that is in a library, monitored or requested by them. */
    ALL,

    /** Only shows that they follow, their watchlist and what they have requested. */
    MINE,
}

internal object CalendarScopeSerializer : TolerantEnumSerializer<CalendarScope>(CalendarScope.entries)

/** What the server does about a title without a file. */
enum class CalendarDownload {
    /** It's searched once it can be found. */
    MONITORED,
    DOWNLOADING,

    /** It can be found, but nothing was downloaded yet. */
    MISSING,
}

internal object CalendarDownloadSerializer : TolerantEnumSerializer<CalendarDownload>(CalendarDownload.entries)

/** An episode, or one of the releases of a movie. A movie has an entry for each of them. */
@Serializable
data class CalendarEntry(
    val metadataId: MetadataId,
    /** Null when only newer servers know it. */
    @Serializable(CalendarKindSerializer::class)
    val kind: CalendarKind?,
    val title: String,
    val showId: MetadataId? = null,
    val showTitle: String? = null,
    val seasonId: MetadataId? = null,
    val season: Int? = null,
    val episode: Int? = null,
    /** The same day everywhere, the time isn't known. */
    val date: LocalDate,
    /** Only for movies, null when nobody knows which release it is. */
    @Serializable(ReleaseDateTypeSerializer::class)
    val release: ReleaseDateType? = null,
    /** Whether the user can play it. */
    val isAvailable: Boolean = false,
    /** Only for users who manage downloads. */
    @Serializable(CalendarDownloadSerializer::class)
    val download: CalendarDownload? = null,
    val isSeasonStart: Boolean = false,
    /** Whether no later episode of the season is known. */
    val isSeasonEnd: Boolean = false,
    /** Whether it's part of [CalendarScope.MINE]. */
    val isMine: Boolean = false,
)

/** What comes out in a period, the first day is first. */
@Serializable
data class CalendarResponse(
    val entries: List<CalendarEntry> = emptyList(),
    /** The first day after the period that has an entry, null when none is known. */
    val nextDate: LocalDate? = null,
    /** The last day before the period that has an entry. */
    val previousDate: LocalDate? = null,
    /** False when there are too many entries. Shorter periods have all of them. */
    val isComplete: Boolean = true,
)
