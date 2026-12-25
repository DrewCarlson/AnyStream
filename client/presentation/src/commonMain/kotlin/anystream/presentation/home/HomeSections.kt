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
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.models.api.DiscoveryRow
import anystream.models.api.HomeResponse
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.PinnedRowId
import anystream.models.api.PinnedRowType
import anystream.models.asFriendlyString
import anystream.presentation.media.CardFactory
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.isPartOf
import kotlin.time.Instant

/** Of everything new, each kind has as many at most. */
private const val MAX_RECENT = 20

/** Only sections with content that the user wants to see, in the order they are shown. */
internal fun HomeResponse.toSections(
    libraries: List<Library>,
    userStates: Map<MetadataId, UserMediaState>,
): List<HomeSection> {
    val factory = CardFactory(userStates)
    val choices = layout.withDefaults().toChoices()
    val hiddenIds = choices.toRows().filter(HomeRow::isHidden).mapTo(mutableSetOf(), HomeRow::id)

    fun <T> List<T>.ifShown(type: HomeRowType) = if (type.id in hiddenIds) emptyList() else this
    val newMovies = recentlyAdded.movies.map { (movie, link) -> movie.createdAt to factory.movie(movie, link?.id) }
    val newShows = recentlyAdded.tvShows.map { show -> show.createdAt to factory.show(show) }
    val sections = listOf(
        HomeSection(
            title = HomeRowType.CONTINUE_WATCHING.title,
            cards = toContinueWatching(factory),
            isWatching = true,
            rowId = HomeRowType.CONTINUE_WATCHING.id,
        ),
        HomeSection(
            title = "Recently added",
            cards = (newMovies.ifShown(HomeRowType.RECENTLY_ADDED_MOVIES) + newShows.ifShown(HomeRowType.RECENTLY_ADDED_TV))
                .sortedByDescending { (addedAt, _) -> addedAt }
                .map { (_, card) -> card }
                .take(MAX_RECENT),
            // Several would leave the rest out.
            library = libraries.singleOrNull(),
            albums = recentAlbums.ifShown(HomeRowType.RECENTLY_ADDED_MUSIC),
            books = recentBooks.ifShown(HomeRowType.RECENTLY_ADDED_BOOKS),
            rowId = RECENTLY_ADDED_ROW,
        ),
        HomeSection(
            title = HomeRowType.WATCHLIST.title,
            cards = watchlist.mapNotNull(factory::watchlistItem),
            rowId = HomeRowType.WATCHLIST.id,
        ),
        HomeSection(
            title = HomeRowType.CONTINUE_READING.title,
            books = currentlyReading,
            rowId = HomeRowType.CONTINUE_READING.id,
        ),
        // Servers can send several rows for the same kind of suggestion, one is enough.
    ) + discovery.distinctBy(DiscoveryRow::id).map { row ->
        HomeSection(
            title = row.title,
            cards = row.items.mapNotNull(factory::suggestion),
            library = libraries.firstOrNull { PinnedRowId(PinnedRowType.LIBRARY, it.id.value).toString() == row.id },
            rowId = row.id,
        )
    }
    val places = choices.withIndex().associate { (index, choice) -> choice.id to index }
    return sections
        .filterNot { it.rowId in hiddenIds }
        .sortedBy { places[it.rowId] ?: choices.size }
        .filter { it.items.isNotEmpty() }
}

/**
 * The newest of what is continued, otherwise the last added title with a backdrop. Rows that the user has hidden have none, and
 * audiobooks only have a small cover.
 */
internal fun HomeResponse.toFeatured(
    sections: List<HomeSection>,
    userStates: Map<MetadataId, UserMediaState>,
): MediaCardModel? {
    val continued = sections
        .filter(HomeSection::isWatching)
        .flatMap(HomeSection::cards)
        .firstOrNull { !it.isAudiobook }
    if (continued != null) return continued
    val cards = CardFactory(userStates)
    val movie = recentlyAdded.movies.entries
        .filter { (movie, _) -> movie.id in backdropIds }
        .maxByOrNull { (movie, _) -> movie.createdAt }
    val show = recentlyAdded.tvShows.filter { it.id in backdropIds }.maxByOrNull { it.createdAt }
    return when {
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
}

private fun factsLine(vararg facts: String?): String? = facts.filterNot { it.isNullOrBlank() }.joinToString(" · ").ifEmpty { null }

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
        backdropIds = backdropIds,
    )
}
