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

import anystream.db.UserAccessDao
import anystream.db.UserRatingDao
import anystream.di.ServerScope
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.PersonalRating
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
import io.ktor.server.routing.put
import org.drewcarlson.ktor.permissions.withAnyPermission

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class UserRatingRoutes(
    private val ratingDao: UserRatingDao,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withAnyPermission(Permission.ViewCollection) {
                put("/media/{metadataId}/rating") { setRating() }
            }
        }
    }

    private suspend fun RoutingContext.setRating() {
        val rating = runCatching { call.receive<PersonalRating>() }.getOrNull() ?: return call.respond(UnprocessableEntity)
        if (rating.value !in 1..PersonalRating.MAX && rating.value != null) return call.respond(UnprocessableEntity)
        val metadataId = MetadataId(call.parameters["metadataId"]!!)
        val isKnown = ratingDao.set(checkNotNull(currentUserId()), metadataId, rating.value, contentAccess(userAccessDao))
        call.respond(if (isKnown) NoContent else NotFound)
    }
}
