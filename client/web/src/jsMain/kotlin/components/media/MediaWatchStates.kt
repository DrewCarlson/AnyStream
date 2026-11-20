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
package anystream.components.media

import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.UserMediaState
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.models.completedPercent
import anystream.models.isComplete
import kotlin.time.Instant

/** What the user watched, for older servers from the positions and the watched episodes. */
internal fun MediaLookupResponse.watchStates(): Map<MetadataId, UserMediaState> =
    when (this) {
        is MovieResponse -> userStates.ifEmpty { listOfNotNull(playbackState).toUserStates() }

        is EpisodeResponse -> userStates.ifEmpty { listOfNotNull(playbackState).toUserStates() }

        is SeasonResponse -> userStates.ifEmpty {
            watchedEpisodeIds.associateWith { UserMediaState(watchedAt = Instant.DISTANT_PAST) } + playbackStates.toUserStates()
        }

        is TvShowResponse -> userStates
    }

private fun List<PlaybackState>.toUserStates(): Map<MetadataId, UserMediaState> =
    associate { state ->
        state.metadataId to if (state.isComplete) {
            UserMediaState(watchedAt = state.updatedAt)
        } else {
            UserMediaState(progress = state.completedPercent.takeIf { state.runtime.isPositive() })
        }
    }

/** [id] and everything on the page that is marked with it. Marking a show leaves its specials alone. */
internal fun affectedByMark(
    id: MetadataId,
    title: MediaLookupResponse,
    season: SeasonResponse?,
): Set<MetadataId> {
    val seasons = (title as? TvShowResponse)
        ?.takeIf { it.tvShow.id == id }
        ?.seasons
        .orEmpty()
        .filter { it.seasonNumber > 0 }
    val seasonIds = seasons.mapTo(mutableSetOf(id)) { it.id }
    val episodes = season?.takeIf { it.season.id in seasonIds }?.episodes.orEmpty()
    return seasonIds + episodes.map { it.id }
}
