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

import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.PlaylistInviteBody
import anystream.models.api.PlaylistPeople
import anystream.models.api.PlaylistRight
import anystream.models.api.PlaylistRightBody
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType

/** Who sees a playlist of the current user, with videos or music. */
class PlaylistPeopleApiClient(
    private val core: AnyStreamApiCore,
) {
    suspend fun get(id: UserListId): PlaylistPeople = core.http.get(path(id)).bodyOrThrow()

    /** @param right null takes the playlist back. */
    suspend fun setRight(
        id: UserListId,
        userId: UserId,
        right: PlaylistRight?,
    ) = core.cache.changing(PLAYLISTS_PATH, MUSIC_PLAYLISTS_PATH) {
        if (right == null) {
            core.http.delete("${path(id)}/$userId").orThrow()
        } else {
            core.http
                .put("${path(id)}/$userId") {
                    contentType(ContentType.Application.Json)
                    setBody(PlaylistRightBody(right))
                }.orThrow()
        }
    }

    /** For somebody outside of the household, who then sees the playlist. */
    suspend fun invite(
        id: UserListId,
        username: String,
    ) {
        core.cache.changing(PLAYLISTS_PATH, MUSIC_PLAYLISTS_PATH) {
            core.http
                .post(path(id)) {
                    contentType(ContentType.Application.Json)
                    setBody(PlaylistInviteBody(username))
                }.orThrow()
        }
    }

    /** The playlist of somebody else isn't shared with the current user anymore. */
    suspend fun leave(id: UserListId) = setRight(id, checkNotNull(core.sessionManager.fetchUser()).id, right = null)

    private fun path(id: UserListId) = "/api/playlists/$id/people"
}
