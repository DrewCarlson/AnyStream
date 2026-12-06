/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import anystream.db.NewEpisodesDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.NewEpisodesCount
import anystream.models.api.NewEpisodesSettings
import anystream.models.api.SeenEpisodesBody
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
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import org.drewcarlson.ktor.permissions.withAnyPermission

/** The shows that the current user follows, and what arrived of them. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class NewEpisodesRoutes(
    private val newEpisodesDao: NewEpisodesDao,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/new-episodes") {
            authenticate {
                withAnyPermission(Permission.ViewCollection) {
                    get { call.respond(newEpisodesDao.find(userId(), contentAccess(userAccessDao))) }
                    get("/count") { call.respond(NewEpisodesCount(newEpisodesDao.countUnseen(userId(), contentAccess(userAccessDao)))) }
                    put("/seen") { markSeen() }
                    put("/settings") { changeSettings() }
                    route("/shows/{showId}") {
                        put { setFollowing(true) }
                        delete { setFollowing(false) }
                    }
                }
            }
        }
    }

    private suspend fun RoutingContext.markSeen() {
        val body = runCatching { call.receive<SeenEpisodesBody>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        newEpisodesDao.markSeen(userId(), body.until)
        call.respond(NoContent)
    }

    private suspend fun RoutingContext.changeSettings() {
        val body = runCatching { call.receive<NewEpisodesSettings>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        newEpisodesDao.setFollowsWatched(userId(), body.followsWatched)
        call.respond(NoContent)
    }

    private suspend fun RoutingContext.setFollowing(isFollowing: Boolean) {
        val showId = MetadataId(call.parameters["showId"]!!)
        val isKnown = newEpisodesDao.setFollowing(userId(), showId, isFollowing, contentAccess(userAccessDao))
        call.respond(if (isKnown) NoContent else NotFound)
    }

    private fun RoutingContext.userId() = checkNotNull(currentUserId())
}
