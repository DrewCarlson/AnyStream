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
package anystream.models.api

import anystream.models.*
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

@Poko
@Serializable
class HomeResponse(
    val currentlyWatching: CurrentlyWatching,
    val recentlyAdded: RecentlyAdded,
    val popular: Popular,
    /** Shows whose last episode was finished, most recently watched first. */
    val nextUp: List<NextUp> = emptyList(),
    /** Of the user who asked, for every title in this response. Empty for older servers. */
    val userStates: Map<MetadataId, UserMediaState> = emptyMap(),
    /** What the user wants to watch, last added first. */
    val watchlist: List<WatchlistItem> = emptyList(),
    /** The last added albums, newest first. */
    val recentAlbums: List<MusicAlbum> = emptyList(),
    /** Empty for older servers. */
    val layout: List<HomeRow> = emptyList(),
    /** What the user could watch, without the rows that they have hidden. */
    val discovery: List<DiscoveryRow> = emptyList(),
    /** What the user listens to, last played first. It belongs to what they read. */
    val audiobooks: List<Audiobook> = emptyList(),
    /** Last read first. */
    val currentlyReading: List<Book> = emptyList(),
    /** Newest first. */
    val recentBooks: List<Book> = emptyList(),
    /** Which of the [recentlyAdded] titles have a backdrop. Empty for older servers. */
    val backdropIds: Set<MetadataId> = emptySet(),
    /** Newest first. Empty for older servers. */
    val recentAudiobooks: List<Audiobook> = emptyList(),
    /** Which of the movies and shows in this response have a logo. Empty for older servers. */
    val logoIds: Set<MetadataId> = emptySet(),
    /** What the user listened to, last played first. Empty for older servers. */
    val playedAlbums: List<MusicAlbum> = emptyList(),
)

@Serializable
data class CurrentlyWatching(
    val playbackStates: List<PlaybackState>,
    val movies: Map<PlaybackStateId, Movie>,
    val tvShows: Map<PlaybackStateId, Pair<Episode, TvShow>>,
    val tvSeasons: List<TvSeason>,
)

@Poko
@Serializable
class RecentlyAdded(
    val movies: Map<Movie, MediaLink?>,
    val tvShows: List<TvShow>,
)

@Poko
@Serializable
class Popular(
    val movies: Map<Movie, MediaLink?>,
    val tvShows: List<TvShow>,
)

@Poko
@Serializable
class NextUp(
    val show: TvShow,
    val upNext: UpNext,
    /** When the user watched something of the show last, null for older servers. */
    val watchedAt: Instant? = null,
)

/** What the user wants to watch, also when its row on the home screen is hidden. */
@Poko
@Serializable
class WatchlistResponse(
    /** Last added first. */
    val items: List<WatchlistItem>,
    /** Of the user who asked, for all [items]. */
    val userStates: Map<MetadataId, UserMediaState> = emptyMap(),
)

/** Either a movie or a show. */
@Poko
@Serializable
class WatchlistItem(
    val movie: Movie? = null,
    val tvShow: TvShow? = null,
    /** To play the [movie], null while it has no file. */
    val mediaLinkId: MediaLinkId? = null,
) {
    val metadataId: MetadataId? get() = movie?.id ?: tvShow?.id
}
