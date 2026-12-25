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
import anystream.models.api.PlaylistItem
import anystream.models.api.PlaylistResponse
import io.ktor.client.request.get
import io.ktor.client.request.parameter

/** The playlists of the current user with movies and episodes. */
class PlaylistsApiClient(
    core: AnyStreamApiCore,
) : UserPlaylistsApiClient(core, "/api/playlists") {
    suspend fun get(id: UserListId): PlaylistResponse = core.http.get("$path/$id").bodyOrThrow()

    /** What is played one after the other, [id] can also be the one of a [ShuffledShow]. */
    suspend fun getPlayedTitles(id: UserListId): List<PlaylistItem> = ShuffledShow.parse(id)?.let { getEpisodes(it) } ?: get(id).items

    suspend fun getEpisodes(show: ShuffledShow): List<PlaylistItem> =
        core.http.get("/api/media/${show.showId.value}/shuffle") { parameter("seed", show.seed) }.bodyOrThrow()
}
