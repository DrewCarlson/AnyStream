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

import anystream.db.PlaylistShareDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.PlaylistInviteBody
import anystream.models.api.PlaylistRightBody
import anystream.service.PlaylistNotifier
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

/** Who sees a playlist, the same for those with videos and with music. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class PlaylistShareRoutes(
    private val shareDao: PlaylistShareDao,
    private val playlistNotifier: PlaylistNotifier,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/playlists/{playlistId}/people") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get { getPeople() }
                    post { invite() }
                    route("/{userId}") {
                        put { share() }
                        delete { change { shareDao.remove(currentUser(), playlistId(), personId()) } }
                    }
                }
            }
        }
    }

    private suspend fun RoutingContext.getPeople() {
        val people = shareDao.findPeople(currentUser(), playlistId()) ?: return call.respond(NotFound)
        call.respond(people)
    }

    private suspend fun RoutingContext.invite() {
        val body = runCatching { call.receive<PlaylistInviteBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        change { shareDao.invite(currentUser(), playlistId(), body.username.trim(), body.right) }
    }

    private suspend fun RoutingContext.share() {
        val body = runCatching { call.receive<PlaylistRightBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        change { shareDao.share(currentUser(), playlistId(), personId(), body.right) }
    }

    private suspend fun RoutingContext.change(change: suspend () -> Boolean) =
        call.respond(if (playlistNotifier.announce(playlistId(), change)) NoContent else NotFound)

    private fun RoutingContext.currentUser(): UserId = checkNotNull(currentUserId())

    private fun RoutingContext.playlistId() = UserListId(call.parameters["playlistId"]!!)

    private fun RoutingContext.personId() = UserId(call.parameters["userId"]!!)
}
