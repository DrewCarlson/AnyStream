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
import anystream.models.api.DiscoveryRow
import anystream.models.api.HomeResponse
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.PinnedRowId
import anystream.models.api.PinnedRowType
import anystream.presentation.media.CardFactory
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.isPartOf
import kotlin.time.Instant

/** Only sections with content that the user wants to see, in the order they are shown. */
internal fun HomeResponse.toSections(
    libraries: List<Library>,
    userStates: Map<MetadataId, UserMediaState>,
): List<HomeSection> {
    val cards = CardFactory(userStates)

    fun library(kind: MediaKind) = libraries.firstOrNull { it.mediaKind == kind }
    val sections = listOf(
        HomeSection("Continue Watching", toContinueWatching(cards), isWatching = true, rowId = HomeRowType.CONTINUE_WATCHING.id),
        HomeSection("Watchlist", watchlist.mapNotNull(cards::watchlistItem), rowId = HomeRowType.WATCHLIST.id),
        HomeSection(
            title = "Recently Added Movies",
            cards = recentlyAdded.movies.map { (movie, link) -> cards.movie(movie, link?.id) },
            library = library(MediaKind.MOVIE),
            rowId = HomeRowType.RECENTLY_ADDED_MOVIES.id,
        ),
        HomeSection(
            title = "Recently Added TV",
            cards = recentlyAdded.tvShows.map { cards.show(it) },
            library = library(MediaKind.TV),
            rowId = HomeRowType.RECENTLY_ADDED_TV.id,
        ),
        HomeSection(
            title = "Recently Added Music",
            cards = emptyList(),
            library = library(MediaKind.MUSIC),
            albums = recentAlbums,
            rowId = HomeRowType.RECENTLY_ADDED_MUSIC.id,
        ),
        HomeSection("Continue Reading", cards = emptyList(), books = currentlyReading, rowId = HomeRowType.CONTINUE_READING.id),
        HomeSection(
            title = "Recently Added Books",
            cards = emptyList(),
            library = library(MediaKind.BOOK),
            books = recentBooks,
            rowId = HomeRowType.RECENTLY_ADDED_BOOKS.id,
        ),
    ) + discovery.map { row ->
        HomeSection(
            title = row.title,
            cards = row.items.mapNotNull(cards::suggestion),
            library = libraries.firstOrNull { PinnedRowId(PinnedRowType.LIBRARY, it.id.value).toString() == row.id },
            rowId = row.id,
        )
    }
    val places = layout.withIndex().associate { (index, row) -> row.id to index }
    val hiddenIds = layout.filter(HomeRow::isHidden).map(HomeRow::id)
    val popularSections = listOf(
        HomeSection("Popular Movies", popular.movies.map { (movie, link) -> cards.movie(movie, link?.id) }),
        HomeSection("Popular TV", popular.tvShows.map { cards.show(it) }),
    )
    return (sections.filterNot { it.rowId in hiddenIds }.sortedBy { places[it.rowId] ?: layout.size } + popularSections)
        .filter { it.cards.isNotEmpty() || it.albums.isNotEmpty() || it.books.isNotEmpty() }
}

/** What was started, also books, and the next episodes of shows, what was watched last comes first. */
internal fun HomeResponse.toContinueWatching(cards: CardFactory): List<MediaCardModel> {
    val started = currentlyWatching.run {
        playbackStates.mapNotNull { state ->
            val card = movies[state.id]?.let { cards.resumedMovie(it, state) }
                ?: tvShows[state.id]?.let { (episode, show) -> cards.resumedEpisode(episode, show, state) }
            card?.let { state.updatedAt to it }
        }
    }
    val books = audiobooks.mapNotNull { book -> book.progress?.let { it.updatedAt to cards.audiobook(book) } }
    // Older servers don't tell the time, then these come last.
    val next = nextUp.map { (it.watchedAt ?: Instant.DISTANT_PAST) to cards.nextUp(it) }
    return (started + books + next)
        .sortedByDescending { (watchedAt, _) -> watchedAt }
        .map { (_, card) -> card }
        // Several files of the same title may have been started.
        .distinctBy(MediaCardModel::metadataId)
}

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
        recentAlbums = recentAlbums,
        layout = layout,
        audiobooks = audiobooks,
        discovery = discovery.map { row -> DiscoveryRow(row.id, row.title, row.items.filterNot { it.metadataId in ids }) },
        currentlyReading = currentlyReading,
        recentBooks = recentBooks,
    )
}

internal fun HomeResponse.withLayout(rows: List<HomeRow>): HomeResponse =
    HomeResponse(
        currentlyWatching = currentlyWatching,
        recentlyAdded = recentlyAdded,
        popular = popular,
        nextUp = nextUp,
        userStates = userStates,
        watchlist = watchlist,
        recentAlbums = recentAlbums,
        layout = rows,
        // What the user has just removed is still in the response.
        discovery = discovery.filter { row -> PinnedRowId.parse(row.id) == null || rows.any { it.id == row.id } },
        audiobooks = audiobooks,
        currentlyReading = currentlyReading,
        recentBooks = recentBooks,
    )
