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
package anystream.presentation.home

import anystream.models.Library
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.api.CurrentlyWatching
import anystream.models.api.HomeResponse
import anystream.presentation.media.CardFactory
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.isPartOf

/** Only sections with content, in the order they are shown. */
internal fun HomeResponse.toSections(
    libraries: List<Library>,
    userStates: Map<MetadataId, UserMediaState>,
): List<HomeSection> {
    val cards = CardFactory(userStates)

    fun library(kind: MediaKind) = libraries.firstOrNull { it.mediaKind == kind }
    return listOf(
        HomeSection("Continue Watching", currentlyWatching.toCards(cards), isWatching = true),
        HomeSection("Next Up", nextUp.map(cards::nextUp), isWatching = true),
        HomeSection("Watchlist", watchlist.mapNotNull(cards::watchlistItem)),
        HomeSection(
            title = "Recently Added Movies",
            cards = recentlyAdded.movies.map { (movie, link) -> cards.movie(movie, link?.id) },
            library = library(MediaKind.MOVIE),
        ),
        HomeSection(
            title = "Recently Added TV",
            cards = recentlyAdded.tvShows.map { cards.show(it) },
            library = library(MediaKind.TV),
        ),
        HomeSection("Popular Movies", popular.movies.map { (movie, link) -> cards.movie(movie, link?.id) }),
        HomeSection("Popular TV", popular.tvShows.map { cards.show(it) }),
    ).filter { it.cards.isNotEmpty() }
}

private fun CurrentlyWatching.toCards(cards: CardFactory): List<MediaCardModel> =
    playbackStates
        .mapNotNull { state ->
            movies[state.id]?.let { cards.resumedMovie(it, state) }
                ?: tvShows[state.id]?.let { (episode, show) -> cards.resumedEpisode(episode, show, state) }
        }
        // Several files of the same title may have been started.
        .distinctBy(MediaCardModel::metadataId)

/**
 * @param ids titles that were changed, which also ends watching them.
 * @param unlistedIds what was removed from the watchlist.
 */
internal fun HomeResponse.without(
    ids: Set<MetadataId>,
    unlistedIds: Set<MetadataId>,
): HomeResponse {
    if (ids.isEmpty() && unlistedIds.isEmpty()) return this
    return HomeResponse(
        currentlyWatching = currentlyWatching.copy(
            playbackStates = currentlyWatching.playbackStates.filterNot { state ->
                val episode = currentlyWatching.tvShows[state.id]
                currentlyWatching.movies[state.id]?.id in ids || episode?.run { first.isPartOf(ids) || second.id in ids } == true
            },
        ),
        recentlyAdded = recentlyAdded,
        popular = popular,
        nextUp = nextUp.filterNot { it.show.id in ids || it.upNext.episode.isPartOf(ids) },
        userStates = userStates,
        watchlist = watchlist.filterNot { it.metadataId in unlistedIds },
    )
}
