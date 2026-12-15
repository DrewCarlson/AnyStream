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
package anystream.presentation.newepisodes

import anystream.models.api.NewEpisode
import anystream.models.api.UpcomingEpisode
import anystream.presentation.core.ScreenModel
import anystream.presentation.history.toDayLabel
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlin.time.Instant

data class NewEpisodesScreenModel(
    /** The newest is first, null until they are loaded. */
    val episodes: List<NewEpisode>? = null,
    /** The next one is first, also empty when the server doesn't know them. */
    val upcoming: List<UpcomingEpisode> = emptyList(),
    /** Whether shows are followed because an episode was watched. */
    val followsWatched: Boolean = true,
    val isLoading: Boolean = false,
    val failure: String? = null,
    val hasFailedToChange: Boolean = false,
    val onSetFollowsWatched: (Boolean) -> Unit = {},
    val onRetry: () -> Unit = {},
) : ScreenModel

/** Like "S1 · E2 · Pilot". */
val NewEpisode.details: String
    get() = listOfNotNull(season?.let { "S$it" }, episode?.let { "E$it" }, title.ifEmpty { null }).joinToString(" · ")

/** By the day in [zone], like "Today" or "Jan 5, 2024". */
fun List<NewEpisode>.groupByDay(
    now: Instant,
    zone: TimeZone = TimeZoneContext.System.currentTimeZone(),
): Map<String, List<NewEpisode>> = groupBy { it.arrivedAt.toDayLabel(now, zone) }

/** What there is little room for, null when nothing is new. */
fun Int?.toBadge(): String? =
    when {
        this == null || this <= 0 -> null
        this > 99 -> "99+"
        else -> toString()
    }
