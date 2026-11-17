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
package anystream.presentation.player

import anystream.client.api.LibraryApiClient
import anystream.models.Episode
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.UpNext
import anystream.presentation.media.toPlayModel
import kotlinx.coroutines.CancellationException

/** What can be played before and after an episode. */
data class AdjacentEpisodes(
    val previous: UpNext? = null,
    val next: UpNext? = null,
)

val UpNext.title: String
    get() = "S${episode.seasonNumber} E${episode.number} · ${episode.name}"

/** @param metadata of what is playing, only episodes have others around them. */
suspend fun LibraryApiClient.findAdjacentEpisodes(metadata: MediaLookupResponse?): AdjacentEpisodes {
    if (metadata !is EpisodeResponse) return AdjacentEpisodes()
    return AdjacentEpisodes(
        previous = metadata.previousPlayable ?: findPlayable(metadata.previousEpisode),
        next = metadata.nextPlayable ?: findPlayable(metadata.nextEpisode),
    )
}

/** Older servers only tell which episode it is, not whether it has a file. */
private suspend fun LibraryApiClient.findPlayable(episode: Episode?): UpNext? {
    if (episode == null) return null
    return try {
        lookupMedia(episode.id).toPlayModel()?.let { UpNext(episode, it.mediaLinkId) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
}
