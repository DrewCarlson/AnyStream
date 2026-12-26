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
package anystream.client.api

import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.models.api.AddToPlaylistResponse
import anystream.models.api.MovePlaylistItemBody
import anystream.models.api.Playlist
import anystream.models.api.PlaylistBody
import io.ktor.client.request.delete
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

/** What the current user does with playlists of videos and of music alike. */
abstract class UserPlaylistsApiClient internal constructor(
    protected val core: AnyStreamApiCore,
    protected val path: String,
) {
    /** All playlists that the current user can see. */
    val all: CachedRequest<List<Playlist>> = core.cache.request(path, isStored = true)

    private inline fun <T> changing(change: () -> T): T = core.cache.changing(path, change = change)

    suspend fun create(name: String): Playlist =
        changing {
            core.http
                .post(path) {
                    contentType(ContentType.Application.Json)
                    setBody(PlaylistBody(name))
                }.bodyOrThrow()
        }

    suspend fun rename(
        id: UserListId,
        name: String,
    ) {
        changing {
            core.http
                .put("$path/$id") {
                    contentType(ContentType.Application.Json)
                    setBody(PlaylistBody(name))
                }.orThrow()
        }
    }

    suspend fun delete(id: UserListId) {
        changing { core.http.delete("$path/$id").orThrow() }
    }

    /** Seasons and shows stand for their episodes, albums and artists for their tracks. Returns how many titles are new in the playlist. */
    suspend fun add(
        id: UserListId,
        mediaId: MetadataId,
    ): Int =
        changing {
            core.http
                .put("$path/$id/items/$mediaId")
                .bodyOrThrow<AddToPlaylistResponse>()
                .added
        }

    suspend fun remove(
        id: UserListId,
        mediaId: MetadataId,
    ) {
        changing { core.http.delete("$path/$id/items/$mediaId").orThrow() }
    }

    /** @param before the title that then follows, null to move it to the end. */
    suspend fun move(
        id: UserListId,
        mediaId: MetadataId,
        before: MetadataId?,
    ) {
        changing {
            core.http
                .put("$path/$id/items/$mediaId/position") {
                    contentType(ContentType.Application.Json)
                    setBody(MovePlaylistItemBody(before))
                }.orThrow()
        }
    }
}
