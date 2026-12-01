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
package anystream.client.api

import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MetadataId
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicAlbumsResponse
import anystream.models.api.MusicArtistResponse
import anystream.models.api.MusicArtistsResponse
import io.ktor.client.request.get
import io.ktor.client.request.parameter

/** Older servers answer all of this with the web client. */
class MusicApiClient(
    private val core: AnyStreamApiCore,
) {
    suspend fun getAlbums(
        libraryId: LibraryId,
        offset: Int,
        limit: Int,
        query: LibraryQuery = LibraryQuery(),
    ): MusicAlbumsResponse =
        core.http
            .get("/api/music/library/${libraryId.value}/albums") {
                parameter("offset", offset)
                parameter("limit", limit)
                parameter("sort", query.sort.name)
                parameter("descending", query.descending)
                parameter("genre", query.genre?.value)
                parameter("decade", query.decade)
            }.bodyOrThrow()

    suspend fun getArtists(
        libraryId: LibraryId,
        offset: Int,
        limit: Int,
        isDescending: Boolean = false,
    ): MusicArtistsResponse =
        core.http
            .get("/api/music/library/${libraryId.value}/artists") {
                parameter("offset", offset)
                parameter("limit", limit)
                parameter("descending", isDescending)
            }.bodyOrThrow()

    suspend fun getAlbum(albumId: MetadataId): MusicAlbumResponse = core.http.get("/api/music/albums/${albumId.value}").bodyOrThrow()

    suspend fun getArtist(artistId: MetadataId): MusicArtistResponse = core.http.get("/api/music/artists/${artistId.value}").bodyOrThrow()
}
