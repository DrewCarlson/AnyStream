/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import anystream.models.AverageRating
import anystream.models.Genre
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.TrackLoudness
import kotlinx.serialization.Serializable
import kotlin.time.Duration

@Serializable
data class MusicArtist(
    val id: MetadataId,
    val name: String,
    val albumCount: Int = 0,
    /** The artist, or the album with the picture for it. Null without any. */
    val coverId: MetadataId? = null,
)

@Serializable
data class MusicAlbum(
    val id: MetadataId,
    val title: String,
    val artistId: MetadataId,
    val artist: String,
    val year: Int? = null,
    /** The id of the image, null when there is none. */
    val coverId: MetadataId? = null,
)

@Serializable
data class MusicTrack(
    val id: MetadataId,
    val title: String,
    /** Can be another one than the artist of the album. */
    val artist: String,
    val albumId: MetadataId,
    val album: String,
    val disc: Int? = null,
    val number: Int? = null,
    val duration: Duration = Duration.ZERO,
    /** The file to play. */
    val mediaLinkId: MediaLinkId,
    val coverId: MetadataId? = null,
    /** Null until it was measured. */
    val loudness: TrackLoudness? = null,
)

@Serializable
data class MusicArtistsResponse(
    val artists: List<MusicArtist>,
    val total: Int,
)

@Serializable
data class MusicAlbumsResponse(
    val albums: List<MusicAlbum>,
    val total: Int,
)

@Serializable
data class MusicArtistResponse(
    val artist: MusicArtist,
    val albums: List<MusicAlbum>,
    val libraryId: LibraryId? = null,
    /** Has to be shown with the picture of the artist. */
    val pictureCredit: String? = null,
    val overview: String? = null,
)

@Serializable
data class MusicAlbumResponse(
    val album: MusicAlbum,
    val tracks: List<MusicTrack>,
    val genres: List<Genre> = emptyList(),
    val libraryId: LibraryId? = null,
    val overview: String? = null,
    /** Null for servers that don't know ratings of albums. */
    val personalRating: PersonalRating? = null,
    /** Of all users, null without any rating. */
    val averageRating: AverageRating? = null,
)

/** What a search has found. */
@Serializable
data class MusicResults(
    val artists: List<MusicArtist> = emptyList(),
    val albums: List<MusicAlbum> = emptyList(),
    val tracks: List<MusicTrack> = emptyList(),
) {
    fun isEmpty(): Boolean = artists.isEmpty() && albums.isEmpty() && tracks.isEmpty()
}

/** What an album or an artist could be. */
@Serializable
data class MusicMatch(
    val id: String,
    /** Or the name of an artist. */
    val title: String,
    /** Of an album. */
    val artist: String? = null,
    /** Tells artists of the same name apart. */
    val description: String? = null,
    val year: Int? = null,
    /** The address of a small picture. */
    val pictureUrl: String? = null,
)

@Serializable
data class MusicMatchesResponse(
    val matches: List<MusicMatch>,
    /** The one that it has now, null for none. */
    val currentId: String? = null,
)

/** Null for the one that is found without help. */
@Serializable
data class ChooseMusicMatchBody(
    val id: String? = null,
)
