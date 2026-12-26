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
package anystream.presentation.player

import anystream.client.AnyStreamClientException
import anystream.client.api.LibraryApiClient
import anystream.client.api.PlaylistsApiClient
import anystream.client.downloads.DownloadItem
import anystream.client.downloads.DownloadStatus
import anystream.client.downloads.DownloadTitle
import anystream.client.downloads.StoredExtras
import anystream.models.Episode
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.models.UserMediaState
import anystream.models.api.EpisodeResponse
import anystream.models.api.MediaLookupResponse
import anystream.models.api.NextUp
import anystream.models.api.PlaylistItem
import anystream.models.api.UpNext
import anystream.presentation.media.CardFactory
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.toPlayModel
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlin.time.Duration

/** What can be played before and after an episode or a title of a playlist. */
data class AdjacentEpisodes(
    val previous: PlayNext? = null,
    val next: PlayNext? = null,
) {
    internal fun filter(isKept: (PlayNext) -> Boolean) = AdjacentEpisodes(previous?.takeIf(isKept), next?.takeIf(isKept))
}

/**
 * @param kind what users read before the [title], like "Next episode".
 * @param card the same with its picture, only for what comes next.
 */
data class PlayNext(
    val mediaLinkId: MediaLinkId,
    val title: String,
    val kind: String = "episode",
    val card: MediaCardModel? = null,
)

private fun UpNext.toPlayNext(card: MediaCardModel? = null) =
    PlayNext(mediaLinkId, "S${episode.seasonNumber} E${episode.number} · ${episode.name}", card = card)

/** @param metadata of what is playing, only episodes have others around them. */
suspend fun LibraryApiClient.findAdjacentEpisodes(metadata: MediaLookupResponse?): AdjacentEpisodes {
    if (metadata !is EpisodeResponse) return AdjacentEpisodes()
    return AdjacentEpisodes(
        previous = (metadata.previousPlayable ?: findPlayable(metadata.previousEpisode))?.toPlayNext(),
        next = (metadata.nextPlayable ?: findPlayable(metadata.nextEpisode))?.let {
            it.toPlayNext(CardFactory(metadata.userStates).nextUp(NextUp(metadata.show, it)))
        },
    )
}

/**
 * What is around [mediaLinkId] in a playlist, without titles that have no file.
 *
 * @param known what was around it before. It stays when the playlist can't be loaded, and when [mediaLinkId] was removed
 * from there, unless it was removed too or the playlist was deleted.
 */
suspend fun PlaylistsApiClient.findAdjacentTitles(
    playlistId: UserListId,
    mediaLinkId: MediaLinkId,
    metadataId: MetadataId?,
    known: AdjacentEpisodes = AdjacentEpisodes(),
): AdjacentEpisodes {
    val items = try {
        getPlayedTitles(playlistId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        val isDeleted = (e as? AnyStreamClientException)?.response?.status == HttpStatusCode.NotFound
        return if (isDeleted) AdjacentEpisodes() else known
    }
    // A file with several episodes plays only once, or it would lead back to itself.
    val playable = items.filter { it.mediaLinkId != null }.distinctBy { it.mediaLinkId }
    val index = playable.indexOfFirst { it.mediaLinkId == mediaLinkId }.takeIf { it >= 0 }
        // Another version of it is playing.
        ?: playable.indexOfFirst { it.metadataId == metadataId }.takeIf { it >= 0 }
        ?: return known.filter { title -> playable.any { it.mediaLinkId == title.mediaLinkId } }
    return AdjacentEpisodes(playable.getOrNull(index - 1)?.toPlayNext(), playable.getOrNull(index + 1)?.toPlayNext(isNext = true))
}

private fun PlaylistItem.toPlayNext(isNext: Boolean = false): PlayNext? {
    val name = episode?.run { "$show · S$seasonNumber E$number · $title" } ?: title
    val card = CardFactory(emptyMap()).playlistItem(this, index = 0, size = 1).copy(actions = emptyList())
    return mediaLinkId?.let { PlayNext(it, name, kind = "title", card = card.takeIf { isNext }) }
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

/** Those that can be played without the server. A gap would lead past an episode that wasn't watched. */
fun List<DownloadItem>.findAdjacentEpisodes(mediaLinkId: MediaLinkId): AdjacentEpisodes {
    val record = find { it.mediaLinkId == mediaLinkId }?.record
    val current = record?.title?.episode ?: return AdjacentEpisodes()
    val episodes = filter { it.status == DownloadStatus.Complete }.mapNotNull { item ->
        item.record.title.episode
            ?.takeIf { it.showId == current.showId }
            ?.let { it to item }
    }
    return AdjacentEpisodes(
        previous = episodes
            .findFile(record.extras.previousEpisode, { it.nextEpisode == mediaLinkId }) { it.isBefore(current) }
            ?.let { (episode, item) -> PlayNext(item.mediaLinkId, episode.label) },
        next = episodes
            .findFile(record.extras.nextEpisode, { it.previousEpisode == mediaLinkId }) { current.isBefore(it) }
            ?.let { (episode, item) -> PlayNext(item.mediaLinkId, episode.label, card = item.toCard(episode)) },
    )
}

/**
 * What the server knew about the files can be older than some of them, so an episode without a gap comes first.
 *
 * @param id as the server knew it, which can also be in another season.
 * @param leadsBack whether the server knew it for the other file, when that was downloaded later.
 */
private fun List<Pair<DownloadTitle.Episode, DownloadItem>>.findFile(
    id: MediaLinkId?,
    leadsBack: (StoredExtras) -> Boolean,
    isAdjacent: (DownloadTitle.Episode) -> Boolean,
): Pair<DownloadTitle.Episode, DownloadItem>? {
    val known = find { (_, item) -> item.mediaLinkId == id }
    return known?.takeIf { (episode) -> isAdjacent(episode) }
        ?: find { (episode) -> isAdjacent(episode) }
        ?: known
        ?: find { (_, item) -> leadsBack(item.record.extras) }
}

private fun DownloadItem.toCard(episode: DownloadTitle.Episode): MediaCardModel {
    val runtime = record.info.runtime
    val played = position?.takeIf { runtime.isPositive() }
    return MediaCardModel(
        metadataId = record.title.mediaId,
        title = record.title.name,
        subtitle = episode.label,
        episodeLabel = "S${episode.season} E${episode.number}",
        showId = episode.showId,
        mediaLinkId = mediaLinkId,
        state = played?.let { UserMediaState(progress = (it / runtime).toFloat()) },
        remaining = played?.let { runtime - it }?.takeIf(Duration::isPositive),
    )
}

private fun DownloadTitle.Episode.isBefore(other: DownloadTitle.Episode) = season == other.season && last + 1 == other.number
