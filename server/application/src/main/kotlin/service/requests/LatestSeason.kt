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
package anystream.service.requests

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** An episode of the server or of the metadata provider. */
class EpisodeDate(
    val season: Int,
    /** Null when nobody knows. */
    val airsAt: Instant?,
) {
    /** The day counts, as the time is rarely known. */
    fun isOut(today: LocalDate): Boolean = airsAt != null && airsAt.toLocalDateTime(TimeZone.UTC).date <= today
}

/** The season that users get who ask for the latest one. */
object LatestSeason {
    /**
     * The last one that has started, or the first one when none has. Specials are none.
     *
     * @param today in UTC.
     * @return null for a show without a regular season.
     */
    fun find(
        episodes: Collection<EpisodeDate>,
        today: LocalDate,
    ): Int? {
        val regular = episodes.filter { it.season > 0 }
        return regular.filter { it.isOut(today) }.maxOfOrNull { it.season } ?: regular.minOfOrNull { it.season }
    }
}
