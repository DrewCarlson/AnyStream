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

import anystream.client.api.LibraryApiClient
import anystream.models.MetadataId
import anystream.presentation.home.toContinueWatching
import anystream.presentation.media.CardFactory
import anystream.presentation.media.MediaCardModel
import kotlinx.coroutines.CancellationException

/**
 * What the user can continue with after [playedId], in the order of the home screen. Empty when it can't be loaded.
 *
 * @param playedId is left out, its position can still be stored while it is playing.
 */
suspend fun LibraryApiClient.findContinueWatching(playedId: MetadataId?): List<MediaCardModel> =
    try {
        val home = getHomeData()
        home.toContinueWatching(CardFactory(home.userStates)).filter { it.metadataId != playedId && it.mediaLinkId != null }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        emptyList()
    }

/** [next] starts by itself and comes first, a show is listed only once. */
fun upNextCards(
    next: PlayNext?,
    continueWatching: List<MediaCardModel>,
): List<MediaCardModel> {
    val card = next?.card ?: return continueWatching
    return listOf(card) + continueWatching.filter { it.metadataId != card.metadataId && (it.showId == null || it.showId != card.showId) }
}
