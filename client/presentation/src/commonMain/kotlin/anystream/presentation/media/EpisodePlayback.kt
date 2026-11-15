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
package anystream.presentation.media

import anystream.models.Episode
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingType
import anystream.models.TvSeason
import anystream.models.api.EpisodeResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.completedPercent
import kotlin.time.Duration

/** The server forgets positions past this point once playback ends. */
private const val WATCHED_PERCENT = 0.9f

/** The file to play, with the [playbackState] to resume from. */
internal data class PlayTarget(
    val mediaLinkId: MediaLinkId,
    val playbackState: PlaybackState? = null,
    val episode: Episode? = null,
) {
    fun toModel(): PlayModel.Ready {
        val action = if (playbackState == null) "Play" else "Resume"
        return PlayModel.Ready(
            mediaLinkId = mediaLinkId,
            label = if (episode == null) action else "$action S${episode.seasonNumber} E${episode.number}",
            progress = playbackState?.progress,
            remaining = playbackState?.run { runtime - position }?.takeIf(Duration::isPositive),
        )
    }
}

private val MediaLink.isPlayable: Boolean
    get() = descriptor.isMediaFileLink() && (lifecycleState == null || lifecycleState == "READY")

private val PlaybackState.progress: Float?
    get() = if (runtime.isPositive()) completedPercent else null

internal fun MovieResponse.findPlayTarget(): PlayTarget? = findPlayTarget(mediaLinks, playbackState)

internal fun EpisodeResponse.findPlayTarget(): PlayTarget? = findPlayTarget(mediaLinks, playbackState)

private fun findPlayTarget(
    mediaLinks: List<MediaLink>,
    playbackState: PlaybackState?,
): PlayTarget? {
    val playable = mediaLinks.filter(MediaLink::isPlayable)
    val resumed = playable.firstOrNull { it.id == playbackState?.mediaLinkId }
    val link = resumed ?: playable.firstOrNull() ?: return null
    return PlayTarget(link.id, playbackState.takeIf { resumed != null })
}

/**
 * The episode watched last, the one after it when it was watched to the end,
 * or the first one in the library.
 */
internal fun SeasonResponse.findPlayTarget(): PlayTarget? {
    val playable = sortedEpisodes().filter { playableLink(it.id) != null }
    val state = playbackState
    val current = playable.firstOrNull { it.id == state?.metadataId }
    if (state == null || current == null) {
        return playable.firstOrNull()?.let(::startTarget)
    }
    val next = playable.firstOrNull { it.number > current.number }
    val progress = state.progress
    return if (next != null && progress != null && progress >= WATCHED_PERCENT) {
        startTarget(next)
    } else {
        // The state knows which file was playing when an episode has several.
        PlayTarget(state.mediaLinkId, state, current)
    }
}

private fun SeasonResponse.startTarget(episode: Episode): PlayTarget? =
    playableLink(episode.id)?.let {
        PlayTarget(it.id, episode = episode)
    }

private fun SeasonResponse.playableLink(episodeId: MetadataId): MediaLink? = mediaLinkMap[episodeId]?.takeIf(MediaLink::isPlayable)

private fun SeasonResponse.sortedEpisodes(): List<Episode> = episodes.sortedBy(Episode::number)

internal fun SeasonResponse.toEpisodeModels(): List<EpisodeModel> =
    sortedEpisodes().map { episode ->
        val link = playableLink(episode.id)
        val state = playbackState?.takeIf { it.metadataId == episode.id }
        EpisodeModel(
            episode = episode,
            mediaLinkId = link?.id,
            runtime = (streamEncodings[link?.id]?.videoDuration() ?: state?.runtime)?.takeIf(Duration::isPositive),
            progress = state?.progress,
        )
    }

private fun List<StreamEncoding>.videoDuration(): Duration? =
    firstNotNullOfOrNull { stream ->
        stream.duration.takeIf {
            stream.type ==
                StreamEncodingType.VIDEO
        }
    }

/** Seasons in viewing order, with the specials (season 0) at the end. */
internal fun List<TvSeason>.inViewingOrder(): List<TvSeason> = sortedWith(compareBy({ it.seasonNumber == 0 }, TvSeason::seasonNumber))

internal fun SeasonResponse.episodeBefore(episode: Episode): Episode? = sortedEpisodes().lastOrNull { it.number < episode.number }

internal fun SeasonResponse.episodeAfter(episode: Episode): Episode? = sortedEpisodes().firstOrNull { it.number > episode.number }

internal fun SeasonResponse.firstEpisode(): Episode? = episodes.minByOrNull(Episode::number)

internal fun SeasonResponse.lastEpisode(): Episode? = episodes.maxByOrNull(Episode::number)

/** Specials don't belong before or after any other season. */
internal fun List<TvSeason>.seasonBefore(seasonNumber: Int): TvSeason? =
    filter { it.seasonNumber in 1..<seasonNumber }.maxByOrNull(TvSeason::seasonNumber)

internal fun List<TvSeason>.seasonAfter(seasonNumber: Int): TvSeason? =
    filter {
        seasonNumber in 1..<it.seasonNumber
    }.minByOrNull(TvSeason::seasonNumber)
