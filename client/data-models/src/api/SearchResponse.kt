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

import anystream.models.Episode
import anystream.models.MediaCollection
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Person
import anystream.models.TvShow
import anystream.models.UserMediaState
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

@Poko
@Serializable
class SearchResponse(
    val movies: List<Movie> = emptyList(),
    val tvShows: List<TvShowResult> = emptyList(),
    val episodes: List<EpisodeResult> = emptyList(),
    val mediaLink: Map<MetadataId, MediaLink> = emptyMap(),
    /** Of the user who asked, for every title in this response. Empty for older servers. */
    val userStates: Map<MetadataId, UserMediaState> = emptyMap(),
    /** With titles in the library. */
    val people: List<Person> = emptyList(),
    val collections: List<MediaCollection> = emptyList(),
    val music: MusicResults = MusicResults(),
    val audiobooks: List<Audiobook> = emptyList(),
    val books: List<Book> = emptyList(),
) {
    fun hasResult(): Boolean {
        return movies.isNotEmpty() || tvShows.isNotEmpty() || episodes.isNotEmpty() || people.isNotEmpty() ||
            collections.isNotEmpty() || !music.isEmpty() || audiobooks.isNotEmpty() || books.isNotEmpty()
    }

    @Poko
    @Serializable
    class TvShowResult(
        val tvShow: TvShow,
        val seasonCount: Int,
    )

    @Poko
    @Serializable
    class EpisodeResult(
        val episode: Episode,
        val tvShow: TvShow,
    )
}
