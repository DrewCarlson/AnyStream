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
package anystream.presentation

import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.Episode
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.TvSeason
import anystream.models.TvShow
import anystream.models.UserId
import anystream.models.api.SeasonResponse
import anystream.models.api.UpNext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val epoch = Instant.fromEpochSeconds(0)

internal fun show(id: String) =
    TvShow(
        id = MetadataId(id),
        name = id,
        tmdbId = 1,
        overview = "",
        firstAirDate = null,
        createdAt = epoch,
    )

internal fun season(number: Int) =
    TvSeason(
        id = MetadataId("s$number"),
        name = "Season $number",
        overview = "",
        seasonNumber = number,
        airDate = null,
        tmdbId = null,
    )

internal fun episode(
    season: Int,
    number: Int,
    airDate: Instant? = null,
) = Episode(
    id = MetadataId("s${season}e$number"),
    showId = MetadataId("show"),
    seasonId = MetadataId("s$season"),
    name = "Episode $number",
    tmdbId = 1,
    overview = "",
    airDate = airDate,
    number = number,
    seasonNumber = season,
    tmdbRating = null,
)

internal fun link(
    episode: Episode,
    id: String = "link-${episode.id.value}",
    descriptor: Descriptor = Descriptor.VIDEO,
    lifecycleState: String? = null,
) = MediaLink(
    id = MediaLinkId(id),
    metadataId = episode.id,
    directoryId = DirectoryId("directory"),
    createdAt = epoch,
    updatedAt = epoch,
    mediaKind = MediaKind.TV,
    type = MediaLinkType.LOCAL,
    descriptor = descriptor,
    lifecycleState = lifecycleState,
)

internal fun watched(
    episode: Episode,
    position: Duration,
    runtime: Duration = 40.minutes,
    mediaLinkId: MediaLinkId = link(episode).id,
) = PlaybackState(
    id = PlaybackStateId("state-${episode.id.value}"),
    mediaLinkId = mediaLinkId,
    metadataId = episode.id,
    userId = UserId("user"),
    position = position,
    runtime = runtime,
    createdAt = epoch,
    updatedAt = epoch,
)

/** A season with [episodes] episodes, of which those in [available] have a file. */
internal fun seasonResponse(
    number: Int,
    episodes: Int = 3,
    available: IntRange = 1..episodes,
    playbackState: PlaybackState? = null,
    upNext: UpNext? = null,
) = SeasonResponse(
    show = show("show"),
    season = season(number),
    // The server doesn't sort them.
    episodes = (episodes downTo 1).map { episode(number, it) },
    mediaLinkMap = available.map { episode(number, it) }.associate { it.id to link(it) },
    playbackState = playbackState,
    upNext = upNext,
)
