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
package anystream.presentation.search

import androidx.compose.runtime.Immutable
import anystream.models.MediaCollection
import anystream.models.MetadataId
import anystream.models.Person
import anystream.models.api.Audiobook
import anystream.models.api.Book
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicArtist
import anystream.models.api.MusicTrack
import anystream.models.api.SearchResponse
import anystream.presentation.audiobook.authorNames
import anystream.presentation.audiobook.seriesLabel
import anystream.presentation.books.seriesLabel
import anystream.presentation.collection.sizeLabel
import anystream.presentation.media.CardFactory
import anystream.presentation.media.MediaCardModel
import anystream.presentation.music.albumCountLabel

/** The order is the one of results that fit equally well. */
enum class SearchResultType(
    val title: String,
    /** Of a single result. */
    val label: String,
) {
    MOVIES("Movies", "Movie"),
    SHOWS("Shows", "Show"),
    EPISODES("Episodes", "Episode"),
    COLLECTIONS("Collections", "Collection"),
    ARTISTS("Artists", "Artist"),
    ALBUMS("Albums", "Album"),
    TRACKS("Tracks", "Track"),
    AUDIOBOOKS("Audiobooks", "Audiobook"),
    BOOKS("Books", "Book"),
    PEOPLE("People", "Person"),
}

data class SearchGroup(
    val type: SearchResultType,
    /** Never empty. */
    val results: List<SearchResult>,
)

@Immutable
sealed interface SearchResult {
    val type: SearchResultType

    /** No other result has it. */
    val key: String
    val name: String
    val details: String?

    /** A movie, show or episode. */
    data class Title(
        override val type: SearchResultType,
        val card: MediaCardModel,
    ) : SearchResult {
        override val key: String = "$type/${card.metadataId.value}"
        override val name: String get() = card.title
        override val details: String? get() = card.subtitle
    }

    data class Collection(
        val collection: MediaCollection,
    ) : SearchResult {
        override val type: SearchResultType get() = SearchResultType.COLLECTIONS
        override val key: String = "$type/${collection.id}"
        override val name: String get() = collection.name
        override val details: String get() = collection.sizeLabel
    }

    data class Artist(
        val artist: MusicArtist,
    ) : SearchResult {
        override val type: SearchResultType get() = SearchResultType.ARTISTS
        override val key: String = "$type/${artist.id.value}"
        override val name: String get() = artist.name
        override val details: String get() = albumCountLabel(artist.albumCount)
    }

    data class Album(
        val album: MusicAlbum,
    ) : SearchResult {
        override val type: SearchResultType get() = SearchResultType.ALBUMS
        override val key: String = "$type/${album.id.value}"
        override val name: String get() = album.title
        override val details: String = listOfNotNull(album.artist, album.year).joinToString(" · ")
    }

    data class Track(
        val track: MusicTrack,
    ) : SearchResult {
        override val type: SearchResultType get() = SearchResultType.TRACKS
        override val key: String = "$type/${track.id.value}"
        override val name: String get() = track.title
        override val details: String = "${track.artist} · ${track.album}"
    }

    data class AudiobookTitle(
        val book: Audiobook,
    ) : SearchResult {
        override val type: SearchResultType get() = SearchResultType.AUDIOBOOKS
        override val key: String = "$type/${book.id.value}"
        override val name: String get() = book.title
        override val details: String? = listOfNotNull(book.authorNames.ifEmpty { null }, book.seriesLabel).joinDetails()
    }

    data class BookTitle(
        val book: Book,
    ) : SearchResult {
        override val type: SearchResultType get() = SearchResultType.BOOKS
        override val key: String = "$type/${book.id.value}"
        override val name: String get() = book.title
        override val details: String? = listOfNotNull(book.author, book.seriesLabel).joinDetails()
    }

    data class PersonName(
        val person: Person,
    ) : SearchResult {
        override val type: SearchResultType get() = SearchResultType.PEOPLE
        override val key: String = "$type/${person.id.value}"
        override val name: String get() = person.name
        override val details: String? get() = null
    }
}

/** The square picture, null for those that have none or another one. */
val SearchResult.coverId: MetadataId?
    get() = when (this) {
        is SearchResult.Artist -> artist.coverId
        is SearchResult.Album -> album.coverId
        is SearchResult.Track -> track.coverId
        is SearchResult.AudiobookTitle -> book.coverId
        is SearchResult.BookTitle -> book.coverId
        is SearchResult.Title, is SearchResult.Collection, is SearchResult.PersonName -> null
    }

private fun List<String>.joinDetails(): String? = joinToString(" · ").ifEmpty { null }

internal fun SearchResponse.toResults(): List<SearchResult> {
    val cards = CardFactory(userStates)
    return buildList {
        movies.mapTo(this) { movie ->
            val details = listOfNotNull(movie.releaseYear, movie.contentRating).joinToString(" · ")
            SearchResult.Title(SearchResultType.MOVIES, cards.movie(movie, mediaLink[movie.id]?.id, details))
        }
        tvShows.mapTo(this) { result ->
            val show = result.tvShow
            val seasonCount = result.seasonCount
            val seasons = if (seasonCount == 1) "1 season" else "$seasonCount seasons"
            val details = listOfNotNull(show.releaseYear, seasons).joinToString(" · ")
            SearchResult.Title(SearchResultType.SHOWS, cards.show(show, details))
        }
        episodes.mapTo(this) { result ->
            val card = cards.episode(result.episode, result.tvShow, mediaLink[result.episode.id])
            SearchResult.Title(SearchResultType.EPISODES, card)
        }
        collections.mapTo(this) { SearchResult.Collection(it) }
        music.artists.mapTo(this) { SearchResult.Artist(it) }
        music.albums.mapTo(this) { SearchResult.Album(it) }
        music.tracks.mapTo(this) { SearchResult.Track(it) }
        audiobooks.mapTo(this) { SearchResult.AudiobookTitle(it) }
        books.mapTo(this) { SearchResult.BookTitle(it) }
        people.mapTo(this) { SearchResult.PersonName(it) }
    }
}
