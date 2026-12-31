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
import anystream.models.TvShow
import anystream.models.UserMediaState
import anystream.models.api.Book
import anystream.models.api.DiscoveryRow
import anystream.models.api.HomeResponse
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.MusicAlbum
import anystream.models.api.PinnedRowId
import anystream.models.api.PinnedRowType
import anystream.models.asFriendlyString
import anystream.presentation.media.CardFactory
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.isPartOf
import kotlin.time.Instant

/** Only sections with content that the user wants to see, in the order they are shown. */
internal fun HomeResponse.toSections(
    libraries: List<Library>,
    userStates: Map<MetadataId, UserMediaState>,
): List<HomeSection> {
    val factory = CardFactory(userStates)
    val rows = layout.withDefaults()
    val hiddenIds = rows.filter(HomeRow::isHidden).mapTo(mutableSetOf(), HomeRow::id)

    fun recent(
        type: HomeRowType,
        kind: MediaKind,
        cards: List<MediaCardModel> = emptyList(),
        albums: List<MusicAlbum> = emptyList(),
        books: List<Book> = emptyList(),
    ) = HomeSection(
        title = type.title,
        cards = cards,
        // Several would leave the rest out.
        library = libraries.singleOrNull { it.mediaKind == kind },
        albums = albums,
        books = books,
        rowId = type.id,
    )
    val sections = listOf(
        HomeSection(
            title = HomeRowType.CONTINUE_WATCHING.title,
            cards = toContinueWatching(factory),
            isWatching = true,
            rowId = HomeRowType.CONTINUE_WATCHING.id,
        ),
        recent(
            type = HomeRowType.RECENTLY_ADDED_MOVIES,
            kind = MediaKind.MOVIE,
            cards = recentlyAdded.movies.entries
                .sortedByDescending { (movie, _) -> movie.createdAt }
                .map { (movie, link) -> factory.movie(movie, link?.id) },
        ),
        recent(
            type = HomeRowType.RECENTLY_ADDED_TV,
            kind = MediaKind.TV,
            cards = recentlyAdded.tvShows.sortedByDescending(TvShow::createdAt).map { factory.show(it) },
        ),
        recent(HomeRowType.RECENTLY_ADDED_MUSIC, MediaKind.MUSIC, albums = recentAlbums),
        recent(HomeRowType.RECENTLY_ADDED_AUDIOBOOKS, MediaKind.AUDIOBOOK, cards = recentAudiobooks.map(factory::audiobook)),
        recent(HomeRowType.RECENTLY_ADDED_BOOKS, MediaKind.BOOK, books = recentBooks),
        HomeSection(
            title = HomeRowType.WATCHLIST.title,
            cards = watchlist.mapNotNull(factory::watchlistItem),
            rowId = HomeRowType.WATCHLIST.id,
        ),
        HomeSection(
            title = HomeRowType.CONTINUE_LISTENING.title,
            albums = playedAlbums,
            rowId = HomeRowType.CONTINUE_LISTENING.id,
        ),
        toContinueReading(factory),
        // Servers can send several rows for the same kind of suggestion, one is enough.
    ) + discovery.distinctBy(DiscoveryRow::id).map { row ->
        HomeSection(
            title = row.title,
            cards = row.items.mapNotNull(factory::suggestion),
            library = libraries.firstOrNull { PinnedRowId(PinnedRowType.LIBRARY, it.id.value).toString() == row.id },
            rowId = row.id,
        )
    }
    val places = rows.withIndex().associate { (index, row) -> row.id to index }
    return sections
        .filterNot { it.rowId in hiddenIds }
        .sortedBy { places[it.rowId] ?: rows.size }
        .filter { it.items.isNotEmpty() }
        .map { section -> section.copy(cards = section.cards.map { it.withLogo(logoIds) }) }
}

/** Audiobooks have ids of their own. */
private fun MediaCardModel.withLogo(logoIds: Set<MetadataId>): MediaCardModel = if (titleId in logoIds) copy(hasLogo = true) else this

/**
 * The newest of what is continued, otherwise the last added title with a backdrop. Rows that the user has hidden have none.
 */
internal fun HomeResponse.toFeatured(
    sections: List<HomeSection>,
    userStates: Map<MetadataId, UserMediaState>,
): MediaCardModel? {
    val continued = sections.filter(HomeSection::isWatching).flatMap(HomeSection::cards).firstOrNull()
    if (continued != null) return continued
    val cards = CardFactory(userStates)
    val movie = recentlyAdded.movies.entries
        .filter { (movie, _) -> movie.id in backdropIds }
        .maxByOrNull { (movie, _) -> movie.createdAt }
    val show = recentlyAdded.tvShows.filter { it.id in backdropIds }.maxByOrNull { it.createdAt }
    val card = when {
        movie != null && (show == null || movie.key.createdAt >= show.createdAt) -> {
            val (title, link) = movie
            cards.movie(title, link?.id, factsLine(title.releaseYear, title.runtime.asFriendlyString(), title.contentRating))
        }

        show != null -> {
            cards.show(show, factsLine(show.releaseYear, show.contentRating))
        }

        else -> {
            null
        }
    }
    return card?.withLogo(logoIds)
}

private fun factsLine(vararg facts: String?): String? = facts.filterNot { it.isNullOrBlank() }.joinToString(" · ").ifEmpty { null }

/** The movies and episodes that were started and the next episodes of shows, what was watched last comes first. */
internal fun HomeResponse.toContinueWatching(cards: CardFactory): List<MediaCardModel> {
    val started = currentlyWatching.run {
        playbackStates.mapNotNull { state ->
            val card = movies[state.id]?.let { cards.resumedMovie(it, state) }
                ?: tvShows[state.id]?.let { (episode, show) -> cards.resumedEpisode(episode, show, state) }
            card?.let { state.updatedAt to it }
        }
    }
    // Older servers don't tell the time, then these come last.
    val next = nextUp.map { (it.watchedAt ?: Instant.DISTANT_PAST) to cards.nextUp(it) }
    return (started + next)
        .sortedByDescending { (watchedAt, _) -> watchedAt }
        .map { (_, card) -> card }
        // Several files of the same title may have been started.
        .distinctBy(MediaCardModel::metadataId)
}

/** Books and audiobooks, what was used last comes first. */
private fun HomeResponse.toContinueReading(cards: CardFactory): HomeSection {
    val listened = audiobooks.map { it.id to (it.nextSince ?: it.progress?.updatedAt) }
    val read = currentlyReading.map { it.id to (it.nextSince ?: it.progress?.updatedAt) }
    return HomeSection(
        title = HomeRowType.CONTINUE_READING.title,
        cards = audiobooks.map(cards::audiobook),
        books = currentlyReading,
        rowId = HomeRowType.CONTINUE_READING.id,
        order = (listened + read).sortedByDescending { (_, time) -> time ?: Instant.DISTANT_PAST }.map { (id) -> id },
    )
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
        backdropIds = backdropIds,
        recentAudiobooks = recentAudiobooks,
        logoIds = logoIds,
        playedAlbums = playedAlbums,
    )
}
