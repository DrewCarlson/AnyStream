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

import anystream.db.PersonalStatsDao
import anystream.db.UserAccessDao
import anystream.di.ServerScope
import anystream.models.Permission
import anystream.util.contentAccess
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZoneContext
import org.drewcarlson.ktor.permissions.withAnyPermission

/** Statistics about the current user, which administrators don't get for anybody else. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class PersonalStatsRoutes(
    private val statsDao: PersonalStatsDao,
    private val userAccessDao: UserAccessDao,
) : RoutingController {
    override fun init(parent: Route) {
        parent.authenticate {
            withAnyPermission(Permission.ViewCollection) {
                get("/history/stats") { getStats() }
            }
        }
    }

    suspend fun RoutingContext.getStats() {
        val query = call.request.queryParameters
        val zone = TimeZoneContext.System.getOrNull(query["zone"] ?: "UTC")
        val from = query["from"]?.let(LocalDate.Formats.ISO::parseOrNull)
        val to = query["to"]?.let(LocalDate.Formats.ISO::parseOrNull)
        val isValidPeriod = when {
            from == null -> query["from"] == null && (to != null || query["to"] == null)
            to == null -> query["to"] == null
            else -> from <= to
        }
        if (zone == null || !isValidPeriod) return call.respond(UnprocessableEntity)
        call.respond(statsDao.find(checkNotNull(currentUserId()), contentAccess(userAccessDao), zone, from, to))
    }
}
