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
package anystream.routes

import anystream.db.MusicPlaylistDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.AddToPlaylistResponse
import anystream.models.api.MovePlaylistItemBody
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NoContent
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission

/** Like [PlaylistRoutes] for tracks. They have their own path, because older apps would open them in the video player. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class MusicPlaylistRoutes(
    private val playlistDao: MusicPlaylistDao,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/music/playlists") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get { call.respond(playlistDao.findAll(userId(), contentAccess(userAccessDao))) }
                    post { createPlaylist() }
                    route("/{playlistId}") {
                        get { getPlaylist() }
                        put { renamePlaylist() }
                        delete { respondDone(playlistDao.delete(userId(), playlistId())) }
                        route("/items/{metadataId}") {
                            put { addItem() }
                            delete { respondDone(playlistDao.remove(userId(), playlistId(), metadataId())) }
                            put("/position") { moveItem() }
                        }
                    }
                }
            }
        }
    }

    private suspend fun RoutingContext.getPlaylist() {
        val playlist = playlistDao.findWithTracks(userId(), playlistId(), contentAccess(userAccessDao))
        call.respond(playlist ?: NotFound)
    }

    private suspend fun RoutingContext.createPlaylist() {
        val name = receivePlaylistName() ?: return call.respond(UnprocessableEntity)
        call.respond(playlistDao.create(userId(), name))
    }

    private suspend fun RoutingContext.renamePlaylist() {
        val name = receivePlaylistName() ?: return call.respond(UnprocessableEntity)
        respondDone(playlistDao.rename(userId(), playlistId(), name))
    }

    private suspend fun RoutingContext.addItem() {
        val added = playlistDao.add(userId(), playlistId(), metadataId(), contentAccess(userAccessDao))
        call.respond(added?.let(::AddToPlaylistResponse) ?: NotFound)
    }

    private suspend fun RoutingContext.moveItem() {
        val body = runCatching { call.receive<MovePlaylistItemBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        respondDone(playlistDao.move(userId(), playlistId(), metadataId(), body.before))
    }

    private suspend fun RoutingContext.respondDone(isKnown: Boolean) = call.respond(if (isKnown) NoContent else NotFound)

    private fun RoutingContext.userId(): UserId = checkNotNull(currentUserId())

    private fun RoutingContext.playlistId() = UserListId(call.parameters["playlistId"]!!)

    private fun RoutingContext.metadataId() = MetadataId(call.parameters["metadataId"]!!)
}
