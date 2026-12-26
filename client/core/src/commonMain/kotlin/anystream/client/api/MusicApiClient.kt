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
import anystream.models.Lyrics
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.MusicPreferences
import anystream.models.api.ChooseMusicMatchBody
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicAlbumsResponse
import anystream.models.api.MusicArtistResponse
import anystream.models.api.MusicArtistsResponse
import anystream.models.api.MusicMatchesResponse
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Older servers answer all of this with the web client. */
class MusicApiClient(
    private val core: AnyStreamApiCore,
) {
    private val _preferences = MutableStateFlow(MusicPreferences())

    /** The last ones that the server told, which players follow. */
    val preferences: StateFlow<MusicPreferences> = _preferences.asStateFlow()

    init {
        core.onUserChange { _preferences.value = MusicPreferences() }
    }

    suspend fun getPreferences(): MusicPreferences {
        val previous = _preferences.value
        return core.http
            .get("/api/music/preferences")
            .bodyOrThrow<MusicPreferences>()
            // The user can have changed them since the request was sent.
            .also { _preferences.compareAndSet(previous, it) }
    }

    suspend fun updatePreferences(preferences: MusicPreferences): MusicPreferences =
        core.http
            .put("/api/music/preferences") {
                contentType(ContentType.Application.Json)
                setBody(preferences)
            }.bodyOrThrow<MusicPreferences>()
            .also { _preferences.value = it }

    /** Without any line when the track has none. */
    suspend fun getLyrics(mediaLinkId: MediaLinkId): Lyrics = core.http.get("/api/music/tracks/${mediaLinkId.value}/lyrics").bodyOrThrow()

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

    /**
     * What an album or artist could be.
     *
     * @param title or the name of the artist.
     * @param artist of an album, can be empty.
     */
    suspend fun findMatches(
        id: MetadataId,
        title: String,
        artist: String,
    ): MusicMatchesResponse =
        core.http
            .get("/api/media/${id.value}/music-matches") {
                parameter("title", title)
                parameter("artist", artist)
            }.bodyOrThrow()

    /**
     * @param matchId null to find it without help again.
     * @return false when the details follow later, because the metadata service couldn't answer.
     */
    suspend fun chooseMatch(
        id: MetadataId,
        matchId: String?,
    ): Boolean {
        val response = core.http
            .put("/api/media/${id.value}/music-matches") {
                contentType(ContentType.Application.Json)
                setBody(ChooseMusicMatchBody(matchId))
            }
        response.orThrow()
        return response.status != HttpStatusCode.Accepted
    }
}
