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

import anystream.db.MusicListenDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.MusicMixResponse
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission

/** What the current user has listened to, there is nothing of it for administrators. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class MusicListenRoutes(
    private val listenDao: MusicListenDao,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/music") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get("/library/{libraryId}/listens") { getListens() }
                    get("/mix") { getMix() }
                    delete("/listens") { deleteListens() }
                }
            }
        }
    }

    suspend fun RoutingContext.getListens() {
        val libraryId = LibraryId(call.parameters["libraryId"]!!)
        val access = contentAccess(userAccessDao)
        if (!access.allowsLibrary(libraryId)) return call.respond(NotFound)
        call.respond(listenDao.find(checkNotNull(currentUserId()), libraryId, access))
    }

    suspend fun RoutingContext.getMix() {
        val from = call.request.queryParameters["from"]?.let(::MetadataId) ?: return call.respond(NotFound)
        val tracks = listenDao.findMix(from, checkNotNull(currentUserId()), contentAccess(userAccessDao))
        if (tracks.isEmpty()) return call.respond(NotFound)
        call.respond(MusicMixResponse(tracks))
    }

    suspend fun RoutingContext.deleteListens() {
        listenDao.deleteAll(checkNotNull(currentUserId()))
        call.respond(OK)
    }
}
