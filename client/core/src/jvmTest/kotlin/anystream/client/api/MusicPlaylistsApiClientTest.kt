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

import anystream.client.json
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.models.api.AddToPlaylistResponse
import anystream.models.api.MusicPlaylistResponse
import anystream.models.api.Playlist
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import kotlinx.coroutines.cancel

class MusicPlaylistsApiClientTest :
    FunSpec({
        test("playlists of music have the requests of other playlists at their own path") {
            val id = UserListId("list")
            val playlist = Playlist(id, "List", 0)
            val requests = mutableListOf<String>()
            val (core, engine) = fakeCore { request ->
                val path = request.url.encodedPath
                requests += "${request.method.value} $path ${(request.body as? TextContent)?.text.orEmpty()}".trim()
                respondJson(
                    when {
                        path.endsWith("/items/album") -> {
                            json.encodeToString(AddToPlaylistResponse(12))
                        }

                        request.method == HttpMethod.Post -> {
                            json.encodeToString(playlist)
                        }

                        request.method == HttpMethod.Get && path.endsWith("/list") -> {
                            json.encodeToString(MusicPlaylistResponse(playlist, emptyList()))
                        }

                        request.method == HttpMethod.Get -> {
                            json.encodeToString(listOf(playlist))
                        }

                        else -> {
                            ""
                        }
                    },
                )
            }
            val playlists = MusicPlaylistsApiClient(core)
            playlists.all.get() shouldBe listOf(playlist)
            playlists.create("List") shouldBe playlist
            playlists.get(id).playlist shouldBe playlist
            playlists.add(id, MetadataId("album")) shouldBe 12
            playlists.move(id, MetadataId("track"), before = null)
            playlists.remove(id, MetadataId("track"))
            playlists.rename(id, "Other")
            playlists.delete(id)
            requests shouldContainExactly listOf(
                "GET /api/music/playlists",
                """POST /api/music/playlists {"name":"List"}""",
                "GET /api/music/playlists/list",
                "PUT /api/music/playlists/list/items/album",
                """PUT /api/music/playlists/list/items/track/position {"before":null}""",
                "DELETE /api/music/playlists/list/items/track",
                """PUT /api/music/playlists/list {"name":"Other"}""",
                "DELETE /api/music/playlists/list",
            )
            core.scope.cancel()
            engine.close()
        }
    })
