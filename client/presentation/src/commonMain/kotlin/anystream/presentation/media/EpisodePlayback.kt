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
import anystream.models.UserMediaState
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.SeasonResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.UpNext
import anystream.models.completedPercent
import anystream.models.isComplete
import anystream.presentation.server.text
import kotlin.time.Duration

private val MediaLink.isPlayable: Boolean
    get() = descriptor.isMediaFileLink()

/** Others failed or are still being processed, which doesn't have to keep them from playing. */
private val MediaLink.isReady: Boolean
    get() = lifecycleState == null || lifecycleState == "READY"

private val PlaybackState.progress: Float?
    get() = if (runtime.isPositive()) completedPercent else null

internal fun MediaLookupResponse.playableFiles(): List<MediaLink> =
    mediaLinks.filter(MediaLink::isPlayable).sortedByDescending(MediaLink::isReady)

/**
 * What the main button of a title plays, null without a file.
 *
 * @param fileId the file chosen by the user, if any.
 * @param marked the titles whose positions were forgotten since this was loaded.
 */
fun MediaLookupResponse.toPlayModel(
    fileId: MediaLinkId? = null,
    marked: Set<MetadataId> = emptySet(),
): PlayModel? =
    when (this) {
        is MovieResponse -> findPlayModel(fileId, playbackState.takeUnless { movie.id in marked }, filePositions)

        is EpisodeResponse -> findPlayModel(fileId, playbackState.takeUnless { episode.isPartOf(marked) }, filePositions)

        is TvShowResponse -> upNext?.toPlayModel(marked)

        // Older servers don't send what is up next.
        is SeasonResponse -> (upNext ?: findFirstEpisode())?.toPlayModel(marked)
    }

private fun MediaLookupResponse.findPlayModel(
    fileId: MediaLinkId?,
    playbackState: PlaybackState?,
    filePositions: Map<MediaLinkId, PlaybackState>?,
): PlayModel? {
    val playable = playableFiles()
    val link = playable.firstOrNull { it.id == fileId }
        ?: playable.firstOrNull { it.id == playbackState?.mediaLinkId }
        ?: playable.firstOrNull()
        ?: return null
    // All positions are forgotten together. Older servers only send the latest one, which is only used for its file.
    val position = playbackState?.let { latest ->
        if (filePositions == null) latest.takeIf { it.mediaLinkId == link.id } else filePositions[link.id]
    }
    val play = createPlayModel(link.id, position)
    if (play.progress != null) return play
    return play.copy(timeLeft = streamEncodings[link.id]?.videoDuration()?.takeIf(Duration::isPositive))
}

private fun SeasonResponse.findFirstEpisode(): UpNext? =
    sortedEpisodes().firstNotNullOfOrNull { episode ->
        mediaLinkMap[episode.id]?.takeIf(MediaLink::isPlayable)?.let { UpNext(episode, it.id) }
    }

private fun UpNext.toPlayModel(marked: Set<MetadataId>): PlayModel =
    createPlayModel(mediaLinkId, playbackState.takeUnless { episode.isPartOf(marked) }, episode)

private fun createPlayModel(
    mediaLinkId: MediaLinkId,
    storedState: PlaybackState?,
    episode: Episode? = null,
): PlayModel {
    // The position is only forgotten some time after the player was closed.
    val playbackState = storedState?.takeUnless(PlaybackState::isComplete)
    val action = if (playbackState == null) "Play" else "Resume"
    return PlayModel(
        mediaLinkId = mediaLinkId,
        label = if (episode == null) action else "$action S${episode.seasonNumber} E${episode.number}",
        progress = playbackState?.progress,
        remaining = playbackState?.run { runtime - position }?.takeIf(Duration::isPositive),
        resumedId = playbackState?.metadataId,
    )
}

private fun SeasonResponse.sortedEpisodes(): List<Episode> = episodes.sortedBy(Episode::number)

internal fun SeasonResponse.toEpisodeModels(
    userStates: Map<MetadataId, UserMediaState> = this.userStates,
    downloads: Map<MediaLinkId, EpisodeDownloadModel> = emptyMap(),
): List<EpisodeModel> {
    val playbackStates = (playbackStates + listOfNotNull(playbackState)).associateBy(PlaybackState::metadataId)
    return sortedEpisodes().map { episode ->
        val link = mediaLinkMap[episode.id]?.takeIf(MediaLink::isPlayable)
        val playbackState = playbackStates[episode.id]
        // Older servers don't send it.
        val userState = userStates[episode.id]
        val progress = if (userState == null) playbackState?.progress else userState.progress
        val isWatched = userState?.isWatched ?: playbackState?.isComplete ?: (episode.id in watchedEpisodeIds)
        EpisodeModel(
            episode = episode,
            mediaLinkId = link?.id,
            runtime = (streamEncodings[link?.id]?.videoDuration() ?: playbackState?.runtime)?.takeIf(Duration::isPositive),
            progress = progress,
            isWatched = isWatched,
            download = downloads[link?.id],
            canMarkWatched = userState?.canMarkWatched ?: (!isWatched || progress != null),
            canMarkUnwatched = userState?.canMarkUnwatched ?: (isWatched || progress != null),
            status = if (link == null) acquisitions[episode.id]?.text() else null,
        )
    }
}

internal fun List<StreamEncoding>.videoDuration(): Duration? =
    firstNotNullOfOrNull { stream -> stream.duration.takeIf { stream.type == StreamEncodingType.VIDEO } }

/** Seasons in viewing order, with the specials (season 0) at the end. */
internal fun List<TvSeason>.inViewingOrder(): List<TvSeason> = sortedWith(compareBy({ it.seasonNumber == 0 }, TvSeason::seasonNumber))
