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

import anystream.models.UserListId
import anystream.models.api.MusicPlaylistResponse
import io.ktor.client.request.get

/** The playlists of the current user with tracks. Older servers answer all of this with the web client. */
class MusicPlaylistsApiClient(
    core: AnyStreamApiCore,
) : UserPlaylistsApiClient(core, "/api/music/playlists") {
    suspend fun get(id: UserListId): MusicPlaylistResponse = core.http.get("$path/$id").bodyOrThrow()
}
